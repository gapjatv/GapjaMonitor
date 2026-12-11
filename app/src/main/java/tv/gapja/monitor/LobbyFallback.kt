package tv.gapja.monitor

import android.content.Context
import android.util.Log
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import tv.gapja.monitor.core.GameMode

/**
 * 기본 로비 알아보기 (v5.9) — 등록한 로비 사진으로 로비를 못 찾았을 때(또는 태초/침공이 애매할 때) 쓰는 2순위.
 *
 *   침공로비: 가운데 빨간 띠의 '마계 포탈' 글자 · 빨간 랭킹 깃발
 *   태초로비: 가운데 초록 띠의 '고대 사원' 글자 · 초록 랭킹 깃발
 *   (두 로비는 배치가 똑같고 색만 달라서, 글자와 깃발 모양처럼 서로 다른 부분만 본다)
 *
 * 사진은 앱 안 assets/builtin/lobby/ (짧은 변 1080 기준 회색 사진). 사진 등록 · 사진 보기 화면에는 나오지 않는다.
 * 화면 위에서 30~72% 띠 안에서만, 게임 화면 가로를 380 점으로 줄여서(발열 줄이기),
 * 게임 화면 가로 크기에 맞춘 크기의 0.82~1.2배를 먼저 4가지로 훑고 가장 나은 곳 양옆을 더 본다.
 * 이 기기에서 한 번 맞은 크기를 기억해서, 다음부터는 그 크기와 양옆만 본다.
 *
 * 실제 화면으로 잰 점수 (갤럭시 화면 · 0.85배로 줄인 화면 · 뮤뮤 가로 화면 흉내 · 게임 중 화면 26장):
 *   맞는 로비 0.84~1.00 / 다른 로비 0.49~0.63 / 게임 중 0.48 이하 → 기준 0.72, 두 로비 차이 0.15 이상.
 *   뮤뮤 가로 화면처럼 게임 화면이 좁으면 글자가 너무 작아져서 깃발로 알아본다.
 */
class LobbyFallback(private val ctx: Context?) {

    /** 알아본 결과 — 어느 로비인지, 점수, 무엇으로 알아봤는지(글자/깃발), 다른 로비 점수 */
    class Result(val mode: GameMode, val score: Double, val cue: String, val otherScore: Double)

    private var tpl: Map<String, Mat>? = null
    private var loadTried = false

    /** 이 기기에서 맞았던 크기 번호 (-1 = 아직 모름) — 화면 크기가 바뀌면 다시 찾는다 */
    private var learned = -1
    private var learnedKey = 0L

    /** 시험용: 사진을 직접 넣는다 (key: 침공로비_글자 · 태초로비_글자 · 침공로비_깃발 · 태초로비_깃발) */
    fun setTemplates(m: Map<String, Mat>) { tpl = m; loadTried = true }

    private fun load(): Map<String, Mat>? {
        if (loadTried) return tpl
        loadTried = true
        val c = ctx ?: return null
        val m = HashMap<String, Mat>()
        for (k in KEYS) {
            try {
                val bytes = c.assets.open("$DIR/$k.png").use { it.readBytes() }
                val mat = Imgcodecs.imdecode(MatOfByte(*bytes), Imgcodecs.IMREAD_GRAYSCALE)
                if (!mat.empty()) m[k] = mat
            } catch (e: Exception) {
                Log.w("LobbyFallback", "기본 로비 사진 읽기 실패: $k", e)
            }
        }
        tpl = if (m.size == KEYS.size) m else null
        return tpl
    }

    /**
     * 화면 한 장에서 태초로비 / 침공로비를 알아본다. 아니면 null.
     * @param scr 회색 화면 (짧은 변을 1080 × 화면 축소율로 맞춘 것 — 크기는 게임 화면 가로로 다시 맞춘다)
     * @param area 가로 화면 속 세로 게임 화면 [왼쪽, 오른쪽] (화면 가로 비율) — 세로 화면이면 null
     */
    fun detect(scr: Mat, area: FloatArray?): Result? {
        val t = load() ?: return null
        val w = scr.cols(); val h = scr.rows()
        if (w <= 0 || h <= 0) return null
        val key = w.toLong() * 100_000L + h
        if (key != learnedKey) { learnedKey = key; learned = -1 }
        var x0 = 0; var x1 = w
        if (area != null && w > h) {
            x0 = (area[0] * w).toInt().coerceIn(0, w - 1)
            x1 = (area[1] * w).toInt().coerceIn(x0 + 1, w)
        }
        val y0 = (h * BAND_TOP).toInt(); val y1 = (h * BAND_BOTTOM).toInt()
        if (y1 - y0 < 16 || x1 - x0 < 16) return null
        // 게임 화면 가로를 WORK_W 점으로 줄여서 찾는다 (화면 축소율과 상관없이 같은 일만 한다)
        val work = minOf(1.0, WORK_W / (x1 - x0))
        val sub = scr.submat(y0, y1, x0, x1)
        val band = if (work >= 0.999) sub else Mat().also {
            Imgproc.resize(sub, it, Size((x1 - x0) * work, (y1 - y0) * work), 0.0, 0.0, Imgproc.INTER_AREA)
            sub.release()
        }
        // 사진(짧은 변 1080 기준)을 이 띠에 맞추는 기본 배율 — 게임 화면 가로 / 1080
        val base = (x1 - x0) * work / REF_W
        try {
            // ① 띠 글자 (마계 포탈 / 고대 사원)
            val ti = best(band, t.getValue(K_INV_TEXT), base)
            val tn = best(band, t.getValue(K_NOR_TEXT), base)
            decide(ti, tn, "글자")?.let { return it }
            // ② 랭킹 깃발 (빨강 날개 / 초록 나뭇잎) — 글자가 가려졌거나 너무 작을 때
            val fi = best(band, t.getValue(K_INV_FLAG), base)
            val fn = best(band, t.getValue(K_NOR_FLAG), base)
            return decide(fi, fn, "깃발")
        } finally {
            band.release()
        }
    }

    /**
     * 가장 높은 점수와 그 크기 번호.
     *   크기를 알면: 그 크기와 양옆 · 모르면: 4가지로 훑고, 가장 나은 곳이 그럴듯하면 양옆을 더 본다.
     */
    private fun best(band: Mat, t: Mat, base: Double): Pair<Double, Int> {
        val tried = HashSet<Int>()
        var bs = -1.0; var bi = -1
        fun run(idx: Iterable<Int>) {
            for (i in idx) {
                if (i !in FACTORS.indices || !tried.add(i)) continue
                val sc = matchAt(band, t, base * FACTORS[i])
                if (sc > bs) { bs = sc; bi = i }
            }
        }
        if (learned >= 0) {
            run(listOf(learned, learned - 1, learned + 1))
        } else {
            run(COARSE)
            if (bi >= 0 && bs >= REFINE_MIN) run(listOf(bi - 1, bi + 1))
        }
        return bs to bi
    }

    /** 한 크기로 찾은 점수 — 사진이 너무 작아지거나 띠보다 크면 -1 */
    private fun matchAt(band: Mat, t: Mat, e: Double): Double {
        val tw = kotlin.math.round(t.cols() * e).toInt(); val th = kotlin.math.round(t.rows() * e).toInt()
        if (tw < MIN_SIDE || th < MIN_SIDE || tw > band.cols() || th > band.rows()) return -1.0
        val small = Mat()
        val res = Mat()
        try {
            Imgproc.resize(t, small, Size(tw.toDouble(), th.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.matchTemplate(band, small, res, Imgproc.TM_CCOEFF_NORMED)
            return Core.minMaxLoc(res).maxVal
        } finally {
            small.release(); res.release()
        }
    }

    private fun decide(inv: Pair<Double, Int>, nor: Pair<Double, Int>, cue: String): Result? {
        val invWins = inv.first >= nor.first
        val hi = if (invWins) inv else nor
        val lo = if (invWins) nor else inv
        if (hi.first < THRESHOLD || hi.first - lo.first < MARGIN) return null
        learned = hi.second
        return Result(if (invWins) GameMode.INVASION else GameMode.NORMAL, hi.first, cue, lo.first)
    }

    companion object {
        const val DIR = "builtin/lobby"
        const val K_INV_TEXT = "침공로비_글자"
        const val K_NOR_TEXT = "태초로비_글자"
        const val K_INV_FLAG = "침공로비_깃발"
        const val K_NOR_FLAG = "태초로비_깃발"
        val KEYS = listOf(K_INV_TEXT, K_NOR_TEXT, K_INV_FLAG, K_NOR_FLAG)

        /** 사진을 찍은 화면의 가로 (짧은 변 1080 기준) */
        const val REF_W = 1080.0
        /** 찾는 띠 — 화면 위에서 30% ~ 72% */
        const val BAND_TOP = 0.30
        const val BAND_BOTTOM = 0.72
        /** 게임 화면 가로에 맞춘 크기에 곱해 보는 배율 */
        val FACTORS = doubleArrayOf(0.82, 0.88, 0.94, 1.0, 1.06, 1.13, 1.2)
        /** 크기를 모를 때 먼저 훑는 배율 번호 (0.82 · 0.94 · 1.06 · 1.2) */
        val COARSE = listOf(0, 2, 4, 6)
        /** 훑은 점수가 이 이상이면 양옆 배율도 본다 */
        const val REFINE_MIN = 0.55
        /** 찾을 때 게임 화면 가로를 이만큼(점)으로 줄인다 */
        const val WORK_W = 380.0
        /** 사진이 이보다 작아지면(가로 화면의 글자 등) 그 크기는 보지 않는다 */
        const val MIN_SIDE = 12
        /** 이 점수 이상이고, 다른 로비보다 이만큼 높아야 그 로비로 본다 */
        const val THRESHOLD = 0.72
        const val MARGIN = 0.15
    }
}
