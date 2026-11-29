package tv.gapja.monitor

import android.content.Context
import android.util.Log
import org.json.JSONObject
import tv.gapja.monitor.core.ModeBlock
import tv.gapja.monitor.core.ModeStats
import java.io.File
import java.util.TreeMap

/**
 * 보스 등장 통계 저장소 (v4.2) — PC판 boss_mode_stats.json 과 같은 구조.
 *
 * [하는 일]
 *   1) 이 기기가 직접 쌓은 숫자('내 통계')를 own_mode_stats.json 에 쌓는다.
 *      PC판과 똑같은 기준으로 센다 — 자동 인식된 보스만, 판이 끝나면 판수 +1, 되돌리면 -1.
 *   2) 다른 기기(PC·폰·뮤뮤)가 깃허브에 올린 숫자를 remote_stats/ 폴더에 받아 둔다. (StatsSync 가 받아 온다)
 *   3) '내 통계 + 다른 기기 통계'를 더한 합산 통계를 돌려준다 — 남은 보스 확률은 이 합산으로 계산한다.
 *
 * 각 기기는 자기 숫자만 자기 파일로 올리므로 서로 덮어쓰는 일이 없고, 같은 숫자를 두 번 더하는 일도 없다.
 */
object StatsRepo {

    private const val TAG = "StatsRepo"
    private const val OWN_FILE = "own_mode_stats.json"
    private const val REMOTE_DIR = "remote_stats"

    private val lock = Any()
    private var own: ModeStats? = null
    @Volatile private var ownVersion = 0L

    @Volatile private var mergedCache: ModeStats? = null
    @Volatile private var mergedStamp = ""

    // ── JSON (PC판과 같은 모양) ─────────────────────────────────────

    private fun blockToJson(b: ModeBlock): JSONObject {
        val o = JSONObject()
        o.put("games", b.games)
        o.put("depth_hist", JSONObject().also { j -> TreeMap(b.depthHist).forEach { (k, v) -> j.put(k.toString(), v) } })
        o.put("bosses", JSONObject().also { j -> TreeMap(b.bosses).forEach { (k, v) -> j.put(k, v) } })
        o.put("slots", JSONObject().also { j ->
            TreeMap(b.slots).forEach { (k, v) -> j.put(k, org.json.JSONArray().put(v[0]).put(v[1])) }
        })
        o.put("main_depth_hist", JSONObject().also { j -> TreeMap(b.mainDepthHist).forEach { (k, v) -> j.put(k.toString(), v) } })
        o.put("slot_hist", JSONObject().also { j ->
            TreeMap(b.slotHist).forEach { (boss, h) ->
                j.put(boss, JSONObject().also { hj -> TreeMap(h).forEach { (s, c) -> hj.put(s.toString(), c) } })
            }
        })
        if (b.pred80Hit > 0 || b.pred80Miss > 0)
            o.put("pred80", JSONObject().put("hit", b.pred80Hit).put("miss", b.pred80Miss))
        return o
    }

    fun toJson(s: ModeStats): String =
        JSONObject().put("normal", blockToJson(s.normal)).put("invasion", blockToJson(s.invasion)).toString()

    private fun parseBlock(o: JSONObject?, into: ModeBlock) {
        if (o == null) return
        into.games = o.optInt("games", 0)
        o.optJSONObject("depth_hist")?.let { j ->
            for (k in j.keys()) { val d = k.toIntOrNull() ?: continue; val n = j.optInt(k, 0); if (n > 0) into.depthHist[d] = n }
        }
        o.optJSONObject("bosses")?.let { j ->
            for (k in j.keys()) { val n = j.optInt(k, 0); if (n > 0) into.bosses[k] = n }
        }
        o.optJSONObject("slots")?.let { j ->
            for (k in j.keys()) {
                val a = j.optJSONArray(k) ?: continue
                into.slots[k] = intArrayOf(a.optInt(0, 0), a.optInt(1, 0))
            }
        }
        o.optJSONObject("main_depth_hist")?.let { j ->
            for (k in j.keys()) { val d = k.toIntOrNull() ?: continue; val n = j.optInt(k, 0); if (n > 0) into.mainDepthHist[d] = n }
        }
        o.optJSONObject("slot_hist")?.let { j ->
            for (boss in j.keys()) {
                val h = j.optJSONObject(boss) ?: continue
                val m = HashMap<Int, Int>()
                for (k in h.keys()) { val s = k.toIntOrNull() ?: continue; val n = h.optInt(k, 0); if (n > 0) m[s] = n }
                if (m.isNotEmpty()) into.slotHist[boss] = m
            }
        }
        o.optJSONObject("pred80")?.let { into.pred80Hit = it.optInt("hit", 0); into.pred80Miss = it.optInt("miss", 0) }
    }

    /** boss_mode_stats.json 모양의 글자를 읽는다. 태초·침공 칸이 하나도 없으면 null */
    fun parse(text: String): ModeStats? = try {
        val root = JSONObject(text)
        if (root.optJSONObject("normal") == null && root.optJSONObject("invasion") == null) null
        else ModeStats().also {
            parseBlock(root.optJSONObject("normal"), it.normal)
            parseBlock(root.optJSONObject("invasion"), it.invasion)
        }
    } catch (e: Exception) {
        Log.w(TAG, "통계 해석 실패", e); null
    }

    // ── 내 통계 (이 기기가 직접 쌓은 것) ─────────────────────────────

    private fun ownFile(ctx: Context) = File(ctx.filesDir, OWN_FILE)

    private fun loadOwn(ctx: Context): ModeStats {
        own?.let { return it }
        val s = try {
            val f = ownFile(ctx)
            if (f.exists()) parse(f.readText(Charsets.UTF_8)) ?: ModeStats() else ModeStats()
        } catch (e: Exception) { ModeStats() }
        own = s
        return s
    }

    private fun saveOwn(ctx: Context) {
        try {
            val f = ownFile(ctx)
            val tmp = File(ctx.filesDir, "$OWN_FILE.tmp")
            tmp.writeText(toJson(loadOwn(ctx)), Charsets.UTF_8)
            if (f.exists()) f.delete()
            tmp.renameTo(f)
        } catch (e: Exception) {
            Log.w(TAG, "내 통계 저장 실패", e)
        }
        ownVersion++
    }

    /** 보스가 자동 인식됐을 때 (PC판 record_boss_appearance) */
    fun addAppearance(ctx: Context, invasion: Boolean, name: String, slot: Int?, mainSlot: Int?) {
        synchronized(lock) {
            loadOwn(ctx).block(invasion).addAppearance(name, slot, mainSlot, +1)
            saveOwn(ctx)
        }
    }

    /** 되돌리기·오인식 신고로 지울 때 — 기록했던 값을 그대로 되돌린다 */
    fun revertAppearance(ctx: Context, invasion: Boolean, name: String, slot: Int?, mainSlot: Int?) {
        synchronized(lock) {
            loadOwn(ctx).block(invasion).addAppearance(name, slot, mainSlot, -1)
            saveOwn(ctx)
        }
    }

    /** 한 판이 끝났을 때 (PC판 record_game_played) */
    fun addGame(ctx: Context, invasion: Boolean, depth: Int, mainDepth: Int) {
        synchronized(lock) {
            loadOwn(ctx).block(invasion).addGame(depth, mainDepth)
            saveOwn(ctx)
        }
    }

    /** 깃허브에 올릴 내 통계 글자 (아직 아무것도 안 쌓았으면 null) */
    fun ownBytes(ctx: Context): ByteArray? = synchronized(lock) {
        val s = loadOwn(ctx)
        if (s.isEmpty()) null else toJson(s).toByteArray(Charsets.UTF_8)
    }

    // ── 다른 기기 통계 (깃허브에서 받아 둔 것) ───────────────────────

    private fun remoteDir(ctx: Context) = File(ctx.filesDir, REMOTE_DIR).also { it.mkdirs() }

    fun remoteFile(ctx: Context, name: String) = File(remoteDir(ctx), name)

    fun saveRemote(ctx: Context, name: String, bytes: ByteArray) {
        try {
            val f = remoteFile(ctx, name)
            val tmp = File(remoteDir(ctx), "$name.tmp")
            tmp.writeBytes(bytes)
            if (f.exists()) f.delete()
            tmp.renameTo(f)
        } catch (e: Exception) {
            Log.w(TAG, "받은 통계 저장 실패", e)
        }
    }

    /** 받아 둔 다른 기기 통계 파일 이름들 (mode_pc.json 처럼) */
    fun remoteNames(ctx: Context): List<String> =
        (remoteDir(ctx).listFiles() ?: emptyArray())
            .map { it.name }.filter { it.startsWith("mode_") && it.endsWith(".json") }.sorted()

    /** 'mode_pc.json' → 'pc' */
    fun sourceOf(name: String): String = name.removePrefix("mode_").removeSuffix(".json")

    // ── 합산 ─────────────────────────────────────────────────────

    /** 내 통계 + 받아 둔 다른 기기 통계를 더한 것. (바뀌지 않았으면 이전 계산을 그대로 돌려준다) */
    fun merged(ctx: Context): ModeStats {
        val files = remoteNames(ctx).map { remoteFile(ctx, it) }
        val stamp = ownVersion.toString() + "|" +
                files.joinToString(",") { "${it.name}:${it.lastModified()}:${it.length()}" }
        mergedCache?.let { if (stamp == mergedStamp) return it }
        val total = ModeStats()
        synchronized(lock) { total.mergeFrom(loadOwn(ctx)) }
        for (f in files) {
            try {
                parse(f.readText(Charsets.UTF_8))?.let { total.mergeFrom(it) }
            } catch (e: Exception) {
                Log.w(TAG, "받은 통계 읽기 실패: ${f.name}", e)
            }
        }
        mergedCache = total; mergedStamp = stamp
        return total
    }
}
