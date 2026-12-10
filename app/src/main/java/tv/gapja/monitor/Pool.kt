package tv.gapja.monitor

import android.content.Context
import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import tv.gapja.monitor.core.GameRecord
import tv.gapja.monitor.core.StatTiers
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 전체 사용자 기록 가져오기 (v5.1) + 서버에 판·운영 시간 남기기 (v5.2) — 80R 확률을 더 믿을 만하게 만들기 위해
 * 배포용 '보스알림' 사용자들이 끝낸 판 기록의 합산을 받아 온다.
 *
 *   서버(구글 시트 Apps Script)가 배포용 사용자가 보낸 판 기록을 통계 모양(boss_mode_stats.json)으로 합쳐 둔다.
 *   이 앱은 그 합산(scope=dist)을 remote_stats/mode_dist.json 으로 받아 두고,
 *   기존 합산(내 통계 + 깃허브 PC·폰·뮤뮤)에 그대로 더한다 → StatsRepo.merged() 가 알아서 합친다.
 *
 * ● v5.2: 이 앱(개발자용 '운빨보스알림')도 끝난 판·운영 시간을 서버 시트에 남긴다 — 앱 종류(dev)·뮤뮤/폰·요일이 함께 적힌다.
 *   단, 서버는 개발자용(dev) 줄을 합산 통계에서 빼므로 깃허브 통계와 두 번 세지지 않는다.
 * ● 서버가 아직 새 버전이 아니거나 인터넷이 없으면 아무 일도 없었던 것처럼 지금 방식 그대로 계산한다.
 */
object Pool {

    private const val TAG = "Pool"

    /** 초대 코드·판 기록 서버 (Apps Script 웹 앱) — 배포용과 같은 서버 */
    const val SERVER_URL = "https://script.google.com/macros/s/AKfycbzhGsf_4pBrS7jF2CaWcD6Q97wtOc9-v71_woQyAhWFutAYwKP12vBqy7UXP1Y-IPuClg/exec"

    /** 서버에 남길 앱 종류 — 개발자용 운빨보스알림 = dev (배포용 보스알림은 dist) */
    private const val APP_ID = "dev"
    private const val PENDING_FILE = "pending_games.json"
    private const val PENDING_MAX = 40
    private const val NICK = "개발자"
    private val fileLock = Any()

    /** 받아 둔 배포용 사용자 합산 — StatsRepo 가 다른 기기 통계처럼 함께 더한다 */
    const val DIST_FILE = "mode_dist.json"

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true).followSslRedirects(true)   // Apps Script 는 한 번 다른 주소로 넘겨서 답한다
            .build()
    }
    private val exec = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)
    @Volatile private var lastRunMs = 0L
    @Volatile private var lastGames = -1

    /** 뒤에서 한 번 받아 온다. 이미 하는 중이거나 방금 했으면(minGapMs 안) 건너뛴다. 실패해도 조용히 넘어간다 */
    fun refreshAsync(ctx: Context, force: Boolean = false, minGapMs: Long = 60_000L) {
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        if (!force && now - lastRunMs < minGapMs) return
        if (!running.compareAndSet(false, true)) return
        exec.execute {
            try {
                lastRunMs = System.currentTimeMillis()
                try { flushPending(app) } catch (e: Throwable) { Log.w(TAG, "판 보내기 실패", e) }
                fetch(app)
            } catch (e: Throwable) {
                Log.w(TAG, "전체 기록 받기 실패", e)
            } finally {
                running.set(false)
            }
        }
    }


    // ── 서버로 보내기 (v5.2) ─────────────────────────────────────────

    /** 서버에 알릴 "나" — 개발자용은 초대 코드가 없어서 기기 표식만 쓴다 */
    private class Who(val code: String, val device: String, val nick: String, val src: String, val ver: String)

    private fun deviceId(app: Context): String {
        val raw = try {
            android.provider.Settings.Secure.getString(app.contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: ""
        } catch (_: Exception) { "" }
        val base = raw.ifBlank { android.os.Build.FINGERPRINT ?: "unknown" }
        val hash = MessageDigest.getInstance("SHA-256").digest(("gapjadev:" + base).toByteArray())
        val alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        val sb = StringBuilder()
        for (i in 0 until 12) sb.append(alphabet[(hash[i].toInt() and 0xFF) % alphabet.length])
        return sb.chunked(4).joinToString("-")
    }

    private fun identity(app: Context): Who {
        val src = if (AssetInstaller.deviceTemplateFolder() == "templates_mumu") "mumu" else "phone"
        val ver = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
        return Who("", deviceId(app), NICK, src, ver)
    }

    private fun urlOf(vararg q: Pair<String, String>): okhttp3.HttpUrl? {
        val b = SERVER_URL.toHttpUrlOrNull()?.newBuilder() ?: return null
        for ((k, v) in q) b.addQueryParameter(k, v)
        return b.build()
    }

    private fun call(url: okhttp3.HttpUrl): JSONObject? = try {
        val req = Request.Builder().url(url).header("User-Agent", "GapjaMonitor-Android").build()
        http.newCall(req).execute().use { r ->
            if (r.code != 200) null else JSONObject(r.body?.string() ?: "")
        }
    } catch (_: Exception) { null }

    private fun join(a: JSONArray?): String {
        if (a == null) return ""
        val l = ArrayList<String>()
        for (i in 0 until a.length()) l.add(a.optString(i))
        return l.joinToString(",")
    }

    // 끝난 판 — 인터넷이 없으면 파일에 두었다가 다음에 다시 보낸다
    private fun pendingFile(ctx: Context) = File(ctx.filesDir, PENDING_FILE)

    private fun readPending(ctx: Context): JSONArray = try {
        val f = pendingFile(ctx)
        if (f.exists()) JSONArray(f.readText(Charsets.UTF_8)) else JSONArray()
    } catch (_: Exception) { JSONArray() }

    private fun writePending(ctx: Context, arr: JSONArray) {
        try {
            val f = pendingFile(ctx)
            if (arr.length() == 0) { if (f.exists()) f.delete(); return }
            val tmp = File(ctx.filesDir, "$PENDING_FILE.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (f.exists()) f.delete()
            tmp.renameTo(f)
        } catch (e: Exception) {
            Log.w(TAG, "보낼 판 저장 실패", e)
        }
    }

    /** 끝난 판 한 건을 보낼 목록에 넣고 바로 보내 본다 — stats80: 80R 보스가 인식된 순간의 능력치 (v5.5, 없으면 null) */
    fun enqueueGame(ctx: Context, rec: GameRecord, stats80: Map<String, Int>? = null,
                    statsLast: Map<String, Int>? = null) {
        val app = ctx.applicationContext
        try {
            if (rec.main.isEmpty()) return
            synchronized(fileLock) {
                val arr = readPending(app)
                val o = JSONObject()
                o.put("t", rec.t)
                o.put("main", JSONArray(rec.main))
                o.put("special", JSONArray(rec.special))
                if (stats80 != null) o.put("s80", StatTiers.s80Param(stats80))
                // v5.6: 80R 전에 끝난 판은 끝날 때의 마지막 능력치 (80R 실패 판 비교용)
                if (statsLast != null && statsLast.isNotEmpty()) o.put("slast", StatTiers.s80Param(statsLast))
                arr.put(o)
                val keep = JSONArray()
                for (i in maxOf(0, arr.length() - PENDING_MAX) until arr.length()) keep.put(arr.get(i))
                writePending(app, keep)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "판 보내기 준비 실패", e)
        }
        exec.execute { try { flushPending(app) } catch (e: Throwable) { Log.w(TAG, "판 보내기 실패", e) } }
    }

    private fun flushPending(app: Context) {
        val who = identity(app)
        val items: List<JSONObject> = synchronized(fileLock) {
            val arr = readPending(app)
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        }
        if (items.isEmpty()) return
        var sent = 0
        for (o in items) {
            val url = urlOf(
                "action" to "sgame",
                "app" to APP_ID,
                "device" to who.device,
                "nick" to who.nick,
                "t" to o.optString("t"),
                "main" to join(o.optJSONArray("main")),
                "special" to join(o.optJSONArray("special")),
                "s80" to o.optString("s80", ""),
                "slast" to o.optString("slast", ""),
                "src" to who.src
            ) ?: break
            val res = call(url) ?: break
            val status = res.optString("status")
            if (res.optBoolean("ok") || status == "invalid") sent++ else break
        }
        if (sent > 0) synchronized(fileLock) {
            val cur = readPending(app)
            val rest = JSONArray()
            for (i in sent until cur.length()) rest.put(cur.get(i))
            writePending(app, rest)
        }
    }

    // ── 운영 시간 기록 (v5.2) — 앱을 켜서 보스 인식을 운영한 시각·요일·시간을 서버(구글 시트 [운영기록])에 남긴다 ──
    //    켠 직후 한 번, 켜 둔 동안 10분마다, 끌 때 한 번 보낸다. 같은 켠 시각이면 서버가 그 줄을 갱신한다.
    //    못 보내도 아무 일 없이 넘어간다.

    @Volatile private var sessStartMs = 0L
    @Volatile private var sessLastSentMs = 0L
    private const val SESSION_BEAT_MS = 10L * 60 * 1000

    private fun stamp(ms: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.KOREA).format(java.util.Date(ms))

    /** 인식을 시작했을 때 */
    fun sessionBegin(ctx: Context) {
        if (sessStartMs != 0L) return
        sessStartMs = System.currentTimeMillis()
        sessLastSentMs = 0L
        sessionBeat(ctx)
    }

    /** 켜 둔 동안 자주 불러도 된다 — 10분이 지났을 때만 보낸다 */
    fun sessionBeat(ctx: Context) {
        val start = sessStartMs
        if (start == 0L) return
        val now = System.currentTimeMillis()
        if (sessLastSentMs != 0L && now - sessLastSentMs < SESSION_BEAT_MS) return
        sessLastSentMs = now
        sendSession(ctx.applicationContext, start, now)
    }

    /** 인식을 멈췄을 때 */
    fun sessionEnd(ctx: Context) {
        val start = sessStartMs
        if (start == 0L) return
        sessStartMs = 0L
        sendSession(ctx.applicationContext, start, System.currentTimeMillis())
    }

    private fun sendSession(app: Context, startMs: Long, endMs: Long) {
        exec.execute {
            try {
                val min = ((endMs - startMs) / 60000L).coerceIn(0L, 1440L)
                val who = identity(app)
                val url = urlOf(
                    "action" to "ses",
                    "app" to APP_ID,
                    "code" to who.code,
                    "device" to who.device,
                    "nick" to who.nick,
                    "src" to who.src,
                    "start" to stamp(startMs),
                    "end" to stamp(endMs),
                    "min" to min.toString(),
                    "ver" to who.ver
                ) ?: return@execute
                call(url)
            } catch (e: Throwable) {
                Log.w(TAG, "운영 시간 보내기 실패", e)
            }
        }
    }


    private fun fetch(app: Context) {
        val url = SERVER_URL.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("action", "sget")
            ?.addQueryParameter("scope", "dist")
            ?.build() ?: return
        val req = Request.Builder().url(url).header("User-Agent", "GapjaMonitor-Android").build()
        val body = try {
            http.newCall(req).execute().use { r -> if (r.code == 200) r.body?.string() else null }
        } catch (e: Exception) { null } ?: return
        val ok = try { JSONObject(body).optBoolean("ok") } catch (_: Exception) { false }
        if (!ok) return                                   // 서버가 아직 옛 버전이거나 바쁨 — 있던 것을 그대로 쓴다
        val st = StatsRepo.parse(body) ?: return          // 모양이 이상하면 버린다
        StatsRepo.saveRemote(app, DIST_FILE, body.toByteArray(Charsets.UTF_8))
        val n = st.invasion.games
        if (n != lastGames) {
            lastGames = n
            Bus.log("👥 [전체 기록] 배포용 사용자 침공 ${n}판을 80R 확률 계산에 함께 씁니다.")
            Bus.settingsChanged()
        }
    }
}
