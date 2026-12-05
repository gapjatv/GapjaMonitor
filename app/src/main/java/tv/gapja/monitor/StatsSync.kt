package tv.gapja.monitor

import android.content.Context
import android.util.Base64
import android.util.Log
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tv.gapja.monitor.core.SeqJson
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 보스 통계 자동 동기화 (v4.2) — 폰 · 뮤뮤 · PC 가 깃허브 한 곳(gapjatv/png 의 stats 폴더)에 숫자를 모은다.
 *
 *   stats/mode_<기기>.json : 그 기기가 직접 쌓은 보스 등장 통계 (PC판 boss_mode_stats.json 모양)
 *   stats/seq_<기기>.json  : 그 기기의 판별 시퀀스 기록 (PC판 boss_sequences.json 모양)
 *   <기기> = pc / phone / mumu
 *
 * ● 각 기기는 자기 파일만 올리고, 다른 기기 파일은 받기만 한다 → 서로 덮어쓸 일이 없다.
 * ● 받은 통계는 내 통계에 더해 확률을 계산한다. 받은 시퀀스 기록은 내 기록에 합친다(같은 판은 한 번만).
 * ● 깃허브 열쇠가 있고 '깃허브 자동 저장'이 켜져 있으면 알아서 동작한다. 따로 누를 것이 없다.
 *   (앱 시작 · 한 판이 끝날 때 · 80R 확률을 알리기 전 · 인터넷이 다시 연결될 때 · 감시 중 3분마다)
 */
object StatsSync {

    private const val TAG = "StatsSync"
    private const val DIR = "stats"

    private val exec = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)
    @Volatile private var lastRunMs = 0L

    /** 화면에 보여 줄 마지막 결과 */
    @Volatile var lastMsg: String = ""
        private set
    @Volatile var lastOkMs: Long = 0L
        private set

    fun active(ctx: Context): Boolean = GitHubSync.active(ctx)

    /** 이 기기 이름 — 뮤뮤는 mumu, 핸드폰은 phone */
    fun me(): String = GitHubSync.folder()

    /**
     * 뒤에서 한 번 맞춘다 (받기 + 올리기). 이미 하는 중이거나 방금 했으면(minGapMs 안) 건너뛴다.
     * @param cb 끝났을 때 (화면 스레드가 아닐 수 있음)
     */
    fun syncAsync(ctx: Context, force: Boolean = false, minGapMs: Long = 20_000L, cb: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        // v5.1: 깃허브 열쇠가 없어도, 배포용 사용자 기록 합산은 따로 받아 온다 (실패해도 조용히 넘어감)
        try { Pool.refreshAsync(app, force, minGapMs) } catch (_: Throwable) {}
        if (!active(app)) { cb?.invoke(); return }
        val now = System.currentTimeMillis()
        if (!force && now - lastRunMs < minGapMs) { cb?.invoke(); return }
        if (!running.compareAndSet(false, true)) { cb?.invoke(); return }
        exec.execute {
            try {
                lastRunMs = System.currentTimeMillis()
                val msg = try { run(app) } catch (e: Exception) {
                    Log.w(TAG, "동기화 실패", e); "⚠️ 통계 동기화 실패: ${e.message}"
                }
                lastMsg = msg
                Bus.settingsChanged()
            } finally {
                running.set(false)
            }
            cb?.invoke()
        }
    }

    private fun stamp(): String = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())

    private fun run(app: Context): String {
        val token = Prefs.ghToken(app)
        if (token.isBlank()) return "깃허브 열쇠가 없어 동기화하지 않습니다."
        val me = me()
        val meMode = "mode_$me.json"
        val meSeq = "seq_$me.json"

        // 1) stats 폴더에 무슨 파일이 있는지
        val remote = HashMap<String, String>()   // 파일 이름 → sha
        try {
            GitHubSync.http.newCall(
                GitHubSync.req(token, "${GitHubSync.API}/repos/${GitHubSync.REPO}/contents/$DIR?ref=${GitHubSync.BRANCH}").get().build()
            ).execute().use { r ->
                when (r.code) {
                    200 -> {
                        val arr = JSONArray(r.body?.string() ?: "[]")
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            if (o.optString("type") == "file") remote[o.optString("name")] = o.optString("sha")
                        }
                    }
                    404 -> {}   // 아직 아무도 안 올림
                    401, 403 -> return "❌ 깃허브 열쇠가 맞지 않거나 권한이 없습니다. (맨 아래 '깃허브'에서 확인)"
                    else -> return "⚠️ 깃허브 응답 ${r.code} — 잠시 뒤 다시 시도합니다."
                }
            }
        } catch (e: IOException) {
            return "📶 인터넷이 연결되면 통계를 맞춥니다."
        }

        // 2) 다른 기기 파일 받기
        var gotStats = 0; var gotGames = 0
        for ((name, sha) in remote) {
            if (name == meMode || name == meSeq) continue
            val isMode = name.startsWith("mode_") && name.endsWith(".json")
            val isSeq = name.startsWith("seq_") && name.endsWith(".json")
            if (!isMode && !isSeq) continue
            val cached = StatsRepo.remoteFile(app, name)
            if (cached.exists() && GitHubSync.blobSha(cached.readBytes()) == sha) continue   // 이미 받은 것과 같음
            val bytes = download(token, "$DIR/$name") ?: continue
            if (isMode) {
                if (StatsRepo.parse(String(bytes, Charsets.UTF_8)) == null) continue
                StatsRepo.saveRemote(app, name, bytes); gotStats++
            } else {
                val incoming = SeqJson.parse(String(bytes, Charsets.UTF_8))
                gotGames += SeqRepo(app).mergeIncoming(incoming)
                StatsRepo.saveRemote(app, name, bytes)
            }
        }
        if (gotGames > 0) CaptureService.reloadSeqIfAlive()

        // 3) 내 파일 올리기
        var pushed = 0
        StatsRepo.ownBytes(app)?.let { if (push(token, meMode, it, remote[meMode])) pushed++ }
        val games = SeqRepo(app).load()
        if (games.games.isNotEmpty()) {
            if (push(token, meSeq, games.toJson().toByteArray(Charsets.UTF_8), remote[meSeq])) pushed++
        }

        lastOkMs = System.currentTimeMillis()
        val parts = ArrayList<String>()
        if (gotStats > 0) parts.add("다른 기기 통계 ${gotStats}개 받음")
        if (gotGames > 0) parts.add("시퀀스 기록 ${gotGames}판 합침")
        if (pushed > 0) parts.add("내 통계 ${pushed}개 올림")
        val m = StatsRepo.merged(app).invasion
        val what = if (parts.isEmpty()) "이미 최신입니다" else parts.joinToString(" · ")
        if (parts.isNotEmpty()) Bus.log("☁️ [통계 동기화] $what — 합산 침공 ${m.games}판 (80라운드까지 간 판 ${m.reachedSlot(8)}판)")
        return "✅ ${stamp()} $what"
    }

    /** 파일 내용을 그대로 받는다 (실패하면 null) */
    private fun download(token: String, path: String): ByteArray? = try {
        val url = "${GitHubSync.API}/repos/${GitHubSync.REPO}/contents/${GitHubSync.enc(path)}?ref=${GitHubSync.BRANCH}"
        GitHubSync.http.newCall(
            GitHubSync.req(token, url).header("Accept", "application/vnd.github.raw+json").get().build()
        ).execute().use { r -> if (r.code == 200) r.body?.bytes() else null }
    } catch (e: Exception) { null }

    /** 내 파일을 올린다. 올렸으면 true, 이미 같거나 실패면 false */
    private fun push(token: String, name: String, bytes: ByteArray, knownSha: String?): Boolean {
        var sha = knownSha
        for (attempt in 0 until 2) {
            if (sha != null && sha == GitHubSync.blobSha(bytes)) return false   // 깃허브에 이미 같은 것이 있음
            val path = "$DIR/$name"
            val body = JSONObject().apply {
                put("message", "📊 통계 자동 동기화: $path")
                put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
                put("branch", GitHubSync.BRANCH)
                if (sha != null) put("sha", sha)
            }.toString().toRequestBody(GitHubSync.JSON)
            try {
                GitHubSync.http.newCall(
                    GitHubSync.req(token, "${GitHubSync.API}/repos/${GitHubSync.REPO}/contents/${GitHubSync.enc(path)}").put(body).build()
                ).execute().use { r ->
                    when (r.code) {
                        200, 201 -> return true
                        409, 422 -> {}          // 그 사이 바뀜 → sha 를 다시 알아내서 한 번 더
                        else -> return false
                    }
                }
                // sha 다시 읽기
                GitHubSync.http.newCall(
                    GitHubSync.req(token, "${GitHubSync.API}/repos/${GitHubSync.REPO}/contents/${GitHubSync.enc(path)}?ref=${GitHubSync.BRANCH}").get().build()
                ).execute().use { r ->
                    sha = if (r.code == 200) JSONObject(r.body?.string() ?: "{}").optString("sha").ifBlank { null } else null
                }
            } catch (e: IOException) {
                return false
            }
        }
        return false
    }

    // ── 화면 표시용 ───────────────────────────────────────────────

    fun statusLine(ctx: Context): String {
        if (!active(ctx)) {
            return "☁️ 통계 자동 동기화: 꺼짐 — 맨 아래 '깃허브'에서 열쇠를 넣고 자동 저장을 켜면 " +
                    "PC·폰·뮤뮤 통계가 자동으로 합쳐집니다."
        }
        val m = StatsRepo.merged(ctx)
        val others = StatsRepo.remoteNames(ctx).map { StatsRepo.sourceOf(it).let { n -> if (n == "dist") "배포용 사용자" else n } }
        val sb = StringBuilder()
        sb.append("☁️ 통계 자동 동기화 켜짐 (이 기기: ${me()})\n")
        sb.append("합산 침공 ${m.invasion.games}판 (80라운드까지 간 판 ${m.invasion.reachedSlot(8)}판) · 태초 ${m.normal.games}판\n")
        sb.append("함께 합친 다른 기기: ").append(if (others.isEmpty()) "아직 없음" else others.joinToString(", "))
        if (lastMsg.isNotEmpty()) sb.append("\n").append(lastMsg)
        return sb.toString()
    }
}
