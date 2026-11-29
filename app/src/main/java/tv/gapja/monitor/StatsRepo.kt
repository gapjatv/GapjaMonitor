package tv.gapja.monitor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import tv.gapja.monitor.core.GameRecord
import tv.gapja.monitor.core.PcModeStats
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * PC판 누적 통계(boss_mode_stats.json) 연결 담당 (v4.0)
 *
 * [하는 일]
 *   1) 갑자님이 고른 boss_mode_stats.json 을 읽어 앱 안에 사본(pc_mode_stats.json)으로 보관한다.
 *   2) 그 파일을 '계속 연결'해 둔다 — 남은 보스 확률을 계산하기 전마다 다시 읽어서
 *      PC가 파일을 새로 저장했다면 최신 숫자로 바뀐다. (뮤뮤 공유 폴더에 PC가 저장하면 실시간)
 *   3) 연결한 뒤 앱에서 직접 쌓은 판은 PC 숫자 위에 더해서 확률을 계산한다.
 *      (PC 숫자에 이미 들어 있는 판을 또 세지 않도록, 가져온 기록 판은 더하지 않는다)
 *
 * PC판 파일은 읽기만 한다. 앱이 PC 파일을 고치지는 않는다.
 */
object StatsRepo {

    private const val TAG = "StatsRepo"
    private const val SNAP_FILE = "pc_mode_stats.json"
    private const val IMPORTED_FILE = "imported_seq_keys.txt"
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val MIN_GAP_MS = 3000L

    private val lock = Any()
    @Volatile private var cache: PcModeStats? = null
    @Volatile private var cacheStamp = -1L
    @Volatile private var lastTryMs = 0L
    @Volatile private var lastOkMs = 0L
    @Volatile private var lastError = ""

    private fun snapFile(ctx: Context) = File(ctx.filesDir, SNAP_FILE)

    // ── 읽기 ─────────────────────────────────────────────────────

    /** boss_mode_stats.json 글자를 읽어 침공 통계로 바꾼다. 침공 항목이 없으면 null */
    fun parse(text: String): PcModeStats? {
        return try {
            val inv = JSONObject(text).optJSONObject("invasion") ?: return null
            val slotHist = HashMap<String, Map<Int, Int>>()
            inv.optJSONObject("slot_hist")?.let { sh ->
                for (boss in sh.keys()) {
                    val o = sh.optJSONObject(boss) ?: continue
                    val m = HashMap<Int, Int>()
                    for (k in o.keys()) {
                        val slot = k.toIntOrNull() ?: continue
                        val n = o.optInt(k, 0)
                        if (n > 0) m[slot] = n
                    }
                    slotHist[boss] = m
                }
            }
            val depth = HashMap<Int, Int>()
            inv.optJSONObject("main_depth_hist")?.let { dh ->
                for (k in dh.keys()) {
                    val d = k.toIntOrNull() ?: continue
                    val n = dh.optInt(k, 0)
                    if (n > 0) depth[d] = n
                }
            }
            val p80 = inv.optJSONObject("pred80")
            PcModeStats(
                games = inv.optInt("games", 0),
                slotHist = slotHist,
                mainDepthHist = depth,
                pred80Hit = p80?.optInt("hit", 0) ?: 0,
                pred80Miss = p80?.optInt("miss", 0) ?: 0
            )
        } catch (e: Exception) {
            Log.w(TAG, "PC 통계 해석 실패", e); null
        }
    }

    /** 앱 안에 보관 중인 PC 통계 (없으면 null). 파일이 바뀐 때만 다시 읽는다 */
    fun snapshot(ctx: Context): PcModeStats? {
        val f = snapFile(ctx)
        if (!f.exists()) { cache = null; cacheStamp = -1L; return null }
        val stamp = f.lastModified() * 31 + f.length()
        if (stamp == cacheStamp) return cache
        return synchronized(lock) {
            try {
                val s = parse(f.readText(Charsets.UTF_8))
                cache = s; cacheStamp = stamp; s
            } catch (e: Exception) {
                Log.w(TAG, "보관 사본 읽기 실패", e); null
            }
        }
    }

    fun linked(ctx: Context): Boolean = Prefs.statsUri(ctx).isNotBlank()

    // ── 연결 · 새로 읽기 ─────────────────────────────────────────

    private fun readUri(ctx: Context, uri: Uri): String {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("파일을 열 수 없습니다")
        if (bytes.size > MAX_BYTES) throw IllegalStateException("파일이 너무 큽니다")
        return String(bytes, Charsets.UTF_8)
    }

    private fun storeSnapshot(ctx: Context, text: String) {
        val f = snapFile(ctx)
        val tmp = File(ctx.filesDir, "$SNAP_FILE.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (f.exists()) f.delete()
        tmp.renameTo(f)
        cacheStamp = -1L
    }

    /**
     * 고른 파일을 읽어 보관하고 계속 연결한다. (⚠️ 파일 읽기가 있어서 화면 스레드 밖에서 부른다)
     * @return (성공 여부, 안내 글)
     */
    fun link(ctx: Context, uri: Uri): Pair<Boolean, String> {
        val app = ctx.applicationContext
        return try {
            val text = readUri(app, uri)
            val s = parse(text)
                ?: return false to "❌ 이 파일에는 침공 통계가 없습니다. PC 폴더의 boss_mode_stats.json 이 맞는지 확인해 주세요."
            try {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
                Log.w(TAG, "계속 읽기 권한을 잡지 못했습니다 (이번 한 번만 가져옵니다)", e)
            }
            if (!snapFile(app).exists() || Prefs.statsLinkedAt(app).isBlank()) {
                Prefs.setStatsLinkedAt(app, SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA).format(Date()))
            }
            storeSnapshot(app, text)
            Prefs.setStatsUri(app, uri.toString())
            lastOkMs = System.currentTimeMillis(); lastError = ""
            true to "✅ PC 통계를 연결했습니다 — 침공 ${s.games}판 (80라운드까지 간 판 ${s.reachedSlot(8)}판)"
        } catch (e: Exception) {
            Log.w(TAG, "연결 실패", e)
            false to "❌ PC 통계를 읽지 못했습니다: ${e.message}"
        }
    }

    /** 연결을 끊고 앱 안의 PC 통계 사본도 지운다 — 확률은 다시 앱 기록만으로 계산한다 */
    fun unlink(ctx: Context) {
        val app = ctx.applicationContext
        try {
            val u = Prefs.statsUri(app)
            if (u.isNotBlank()) {
                try {
                    app.contentResolver.releasePersistableUriPermission(
                        Uri.parse(u), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        Prefs.setStatsUri(app, "")
        Prefs.setStatsLinkedAt(app, "")
        snapFile(app).delete()
        cache = null; cacheStamp = -1L; lastError = ""; lastOkMs = 0L
    }

    /**
     * 연결된 파일을 다시 읽어 사본을 최신으로 만든다. (파일 읽기가 있어 화면 스레드 밖에서 부른다)
     * 연결이 없거나 방금 읽었으면(3초 안) 아무것도 하지 않는다.
     * 읽지 못하면 마지막으로 읽은 사본을 그대로 쓴다.
     * @return 안내 글 (연결이 없으면 빈 글)
     */
    fun refresh(ctx: Context, force: Boolean = false): String {
        val app = ctx.applicationContext
        val u = Prefs.statsUri(app)
        if (u.isBlank()) return ""
        val now = System.currentTimeMillis()
        if (!force && now - lastTryMs < MIN_GAP_MS) return ""
        lastTryMs = now
        return try {
            val text = readUri(app, Uri.parse(u))
            val s = parse(text) ?: throw IllegalStateException("침공 통계가 없는 파일입니다")
            val old = snapFile(app)
            val same = old.exists() && old.length() == text.toByteArray(Charsets.UTF_8).size.toLong() &&
                    old.readText(Charsets.UTF_8) == text
            if (!same) storeSnapshot(app, text)
            lastOkMs = now; lastError = ""
            if (same) "✅ PC 통계는 이미 최신입니다 — 침공 ${s.games}판"
            else "🔄 PC 통계를 새로 읽었습니다 — 침공 ${s.games}판 (80라운드까지 간 판 ${s.reachedSlot(8)}판)"
        } catch (e: SecurityException) {
            lastError = "읽기 권한이 사라졌습니다 — 다시 연결해 주세요"
            "⚠️ PC 통계 $lastError (마지막으로 읽은 통계를 씁니다)"
        } catch (e: Exception) {
            lastError = e.message ?: "읽기 실패"
            "⚠️ PC 통계 파일을 읽지 못했습니다: $lastError (마지막으로 읽은 통계를 씁니다)"
        }
    }

    /** 화면 스레드를 막지 않게 뒤에서 새로 읽는다 (결과 글은 cb 로, 화면 스레드가 아닐 수 있음) */
    fun refreshAsync(ctx: Context, force: Boolean = false, cb: ((String) -> Unit)? = null) {
        if (!linked(ctx)) { cb?.invoke(""); return }
        val app = ctx.applicationContext
        Thread {
            val msg = try { refresh(app, force) } catch (e: Exception) { "" }
            cb?.invoke(msg)
        }.start()
    }

    // ── 앱에서 직접 쌓은 판 ─────────────────────────────────────────

    private fun key(g: GameRecord) = g.t + "|" + g.main.joinToString(",")

    /** PC에서 가져온 기록 파일의 판들을 '이미 PC 숫자에 들어 있는 판'으로 표시한다 */
    fun markImported(ctx: Context, games: Collection<GameRecord>) {
        if (games.isEmpty()) return
        try {
            val f = File(ctx.filesDir, IMPORTED_FILE)
            f.appendText(games.joinToString("") { key(it) + "\n" }, Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "가져온 기록 표시 실패", e)
        }
    }

    private fun importedKeys(ctx: Context): Set<String> = try {
        val f = File(ctx.filesDir, IMPORTED_FILE)
        if (f.exists()) f.readLines(Charsets.UTF_8).toHashSet() else emptySet()
    } catch (_: Exception) { emptySet() }

    /**
     * PC 숫자 위에 더할 '앱에서 직접 쌓은 판' —
     * 연결한 시각 이후에 기록됐고, PC 기록 파일에서 가져온 판이 아닌 것만.
     */
    fun localGames(ctx: Context, games: List<GameRecord>): List<GameRecord> {
        val since = Prefs.statsLinkedAt(ctx)
        val imported = importedKeys(ctx)
        return games.filter { (since.isBlank() || it.t >= since) && key(it) !in imported }
    }

    // ── 화면 표시용 ───────────────────────────────────────────────

    fun statusLine(ctx: Context, allGames: List<GameRecord>): String {
        val s = snapshot(ctx)
        if (!linked(ctx) && s == null) {
            return "PC 통계: 연결 안 됨 — 남은 보스 확률은 앱에 쌓인 기록 ${allGames.size}판으로만 계산합니다."
        }
        val sb = StringBuilder()
        if (s != null) {
            sb.append("🔗 PC 통계 연결됨 — 침공 ${s.games}판 (80라운드까지 간 판 ${s.reachedSlot(8)}판)")
            sb.append("\n연결한 뒤 앱에서 직접 쌓은 판 ${localGames(ctx, allGames).size}판을 더해서 계산합니다.")
        } else {
            sb.append("⚠️ PC 통계 파일이 연결돼 있지만 아직 읽은 통계가 없습니다.")
        }
        if (lastError.isNotEmpty()) sb.append("\n⚠️ ").append(lastError).append(" — 마지막으로 읽은 통계를 씁니다.")
        else if (lastOkMs > 0) sb.append("\n마지막으로 읽은 시각 ")
            .append(SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date(lastOkMs)))
        return sb.toString()
    }
}
