package tv.gapja.monitor

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import tv.gapja.monitor.core.StatTiers
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 능력치 줄 읽기 (v5.3) — 방깍 · 공증 · 공속 · 마법회복.
 *
 * 게임 화면 아래쪽(세로 40%~97%) 띠를 '색 그대로, 줄이지 않고' 잘라 와서:
 *   ① 흰색 아이콘 모양(assets/stat/{key}_mask.png) 을 찾는다 — 먼저 반으로 줄여 대충 찾고, 원래 크기로 다시 맞춰 본다.
 *      순서·자리가 바뀌어도, 능력치가 없어서 아이콘이 없어도 괜찮다 (없으면 '못 찾음').
 *   ② 찾은 아이콘 바로 아래 칸에서 흰색·빨간색 글자만 남기고 글자를 하나씩 떼어
 *      0~9 · % 모양(assets/stat/d{0..9,pct}.png, 14×20) 과 비교해서 "1279%" 같은 글자로 만든다.
 *
 * 기준 크기는 뮤뮤 1080×1920 (게임 화면 가로 1080). 다른 크기면 scale = 게임 화면 가로 / 1080 으로 맞춘다.
 * v5.4: 핸드폰·태블릿은 화면 비율에 따라 능력치 줄의 높이와 아이콘 크기가 조금씩 다를 수 있어서
 *   • 띠를 넓게(세로 40~97%) 잡고 그 안 어디에 있든 찾는다 (자리를 고정하지 않음)
 *   • 아이콘 크기도 여러 배율(1.0 · 0.85 · 1.15 · 0.72 · 1.3)을 1초에 하나씩 돌아가며 맞춰 보고,
 *     아이콘 2개 이상이 맞는 배율을 찾으면 그 배율로 고정한다. 30초 동안 하나도 못 찾으면 다시 찾는다.
 * 숫자가 작아서(1080 기준 높이 약 18px) 화면을 줄이면 못 읽는다 — 그래서 이 띠만 원래 크기로 따로 자른다.
 * 녹화 영상 3개(226장)로 시험: 안정된 칸 777개 중 아이콘 모두 찾음, 숫자 773개 정답 · 3개 거름 · 1개는 모양 검사에서 버림.
 *
 * 안드로이드 화면 코드는 쓰지 않는다 (OpenCV 만) — 자료는 load() 에 파일을 여는 함수를 넘겨서 읽는다.
 */
class StatReader private constructor(
    /** 능력치 key → 흰 아이콘 모양 (기준 크기, 0/255) */
    private val masks: Map<String, Mat>,
    /** 글자 모양 (14×20, 0~1 실수) */
    private val glyphs: List<Pair<Char, Mat>>
) {

    // ── 배율 자동 맞춤 (v5.4) ──
    /** 고정한 배율 (null = 아직 찾는 중) */
    var lockedFactor: Double? = null
        private set
    private var rr = 0
    private var missCount = 0
    /** 마지막으로 찾은 능력치 줄의 높이 (띠 안 y, 원래 크기) — 기록용 */
    var lastRowY: Int = -1
        private set
    /** v6.0 마지막으로 찾은 능력치 줄 둘레 (띠 안 왼·위·오른·아래, 아래 숫자 칸까지) — 아이콘 2개 이상일 때만 */
    var lastRowBox: IntArray? = null
        private set

    /** 다른 화면으로 바뀌었을 때 (회전 등) 처음부터 다시 찾는다 */
    fun resetSearch() { lockedFactor = null; rr = 0; missCount = 0 }

    // 크기별로 줄인 아이콘 모양 (scale 이 같으면 다시 만들지 않는다)
    private var cacheScale = -1.0
    private val fullTpl = HashMap<String, Mat>()
    private val coarseTpl = HashMap<String, Mat>()

    private fun prepare(scale: Double) {
        if (abs(scale - cacheScale) < 0.005 && fullTpl.isNotEmpty()) return
        for (m in fullTpl.values) m.release()
        for (m in coarseTpl.values) m.release()
        fullTpl.clear(); coarseTpl.clear()
        for ((k, m) in masks) {
            fullTpl[k] = resized(m, scale)
            coarseTpl[k] = resized(m, scale * COARSE)
        }
        cacheScale = scale
    }

    private fun resized(m: Mat, s: Double): Mat {
        val w = max(4, (m.cols() * s).roundToInt())
        val h = max(4, (m.rows() * s).roundToInt())
        val out = Mat()
        Imgproc.resize(m, out, Size(w.toDouble(), h.toDouble()), 0.0, 0.0,
            if (s < 1.0) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
        return out
    }

    /** 찾은 아이콘 (띠 안 좌표, 원래 크기) */
    private class Icon(val key: String, val x: Int, val y: Int, val w: Int, val h: Int, val score: Double)

    /**
     * 능력치 줄을 읽는다.
     * @param rgb 색 띠 (CV_8UC3, RGB 순서) — bandFromRgba 로 자른 것
     * @param scale 게임 화면 가로 / 1080
     * @return 능력치 key → 읽은 글자 ("1279%", 못 읽으면 null). 아이콘을 못 찾은 능력치는 들어 있지 않다.
     */
    fun read(rgb: Mat, scale: Double): Map<String, String?> {
        val out = HashMap<String, String?>()
        if (rgb.empty() || scale <= 0.1) return out
        val factor = lockedFactor ?: FACTORS[rr % FACTORS.size]
        val sc = scale * factor
        prepare(sc)
        val hsv = Mat(); val white = Mat(); val white2 = Mat(); val red = Mat(); val fill = Mat(); val small = Mat()
        try {
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            // 아이콘: 밝고(V>190) 색이 옅은(S<70) 흰색
            Core.inRange(hsv, Scalar(0.0, 0.0, 191.0), Scalar(180.0, 69.0, 255.0), white)
            // 글자: 흰색(조금 넓게) + 빨간색(숫자가 줄어들 때 빨갛게 바뀐다)
            Core.inRange(hsv, Scalar(0.0, 0.0, 186.0), Scalar(180.0, 79.0, 255.0), white2)
            Core.inRange(rgb, Scalar(191.0, 0.0, 0.0), Scalar(255.0, 174.0, 174.0), red)
            Core.bitwise_or(white2, red, fill)
            Imgproc.resize(white, small, Size(), COARSE, COARSE, Imgproc.INTER_AREA)

            var icons = findIcons(white, small, sc)
            var useScale = sc
            if (lockedFactor == null && icons.isNotEmpty()) {
                // 아직 배율을 못 정했으면: 이 배율과 둘레(±5·10%)를 맞춰 보고, 아이콘 2개 이상이 가장 잘 맞는 배율로 고정한다
                var bestF = factor; var bestN = icons.size; var bestS = icons.map { it.score }.average()
                for (k in FINE) {
                    val f2 = factor * k
                    prepare(scale * f2)
                    val ic2 = findIcons(white, small, scale * f2)
                    if (ic2.isEmpty()) continue
                    val s2 = ic2.map { it.score }.average()
                    if (ic2.size > bestN || (ic2.size == bestN && s2 > bestS + 0.005)) { bestF = f2; bestN = ic2.size; bestS = s2 }
                }
                if (bestF != factor) {
                    useScale = scale * bestF
                    prepare(useScale)
                    icons = findIcons(white, small, useScale)
                }
                if (icons.size >= 2) lockedFactor = bestF else rr++   // 1개뿐이면 다음에 다른 배율도 맞춰 본다
            }
            if (icons.isNotEmpty()) {
                missCount = 0
                lastRowY = icons.map { it.y }.sorted()[icons.size / 2]
                if (icons.size >= 2) lastRowBox = intArrayOf(
                    icons.minOf { it.x }, icons.minOf { it.y },
                    icons.maxOf { it.x + it.w }, icons.maxOf { max(it.y + it.h, it.y + (67 * useScale).roundToInt()) })
            } else if (lockedFactor == null) {
                rr++                      // 이 배율로는 못 찾음 → 다음 배율
            } else if (++missCount >= UNLOCK_AFTER) {
                lockedFactor = null; rr = 0; missCount = 0   // 오래 못 찾으면 다시 찾기
            }
            for (ic in icons) out[ic.key] = readNumber(fill, ic, useScale)
        } catch (_: Throwable) {
            // 읽다가 문제가 생기면 이번 장은 건너뛴다 (이전 값 유지)
        } finally {
            hsv.release(); white.release(); white2.release(); red.release(); fill.release(); small.release()
        }
        return out
    }

    private fun findIcons(white: Mat, small: Mat, scale: Double): List<Icon> {
        val cands = ArrayList<Icon>()
        for ((key, ct) in coarseTpl) {
            val ft = fullTpl[key] ?: continue
            if (ct.cols() > small.cols() || ct.rows() > small.rows()) continue
            // ① 반으로 줄인 화면에서 대충
            val res = Mat()
            val c: Core.MinMaxLocResult
            try {
                Imgproc.matchTemplate(small, ct, res, Imgproc.TM_CCOEFF_NORMED)
                c = Core.minMaxLoc(res)
            } finally { res.release() }
            if (c.maxVal < COARSE_TH) continue
            // ② 그 둘레를 원래 크기로 다시 맞춰 본다
            val pad = max(4, (6 * scale).roundToInt())
            val cx = (c.maxLoc.x / COARSE).roundToInt()
            val cy = (c.maxLoc.y / COARSE).roundToInt()
            val x0 = (cx - pad).coerceIn(0, max(0, white.cols() - ft.cols()))
            val y0 = (cy - pad).coerceIn(0, max(0, white.rows() - ft.rows()))
            val x1 = min(white.cols(), cx + pad + ft.cols())
            val y1 = min(white.rows(), cy + pad + ft.rows())
            if (x1 - x0 < ft.cols() || y1 - y0 < ft.rows()) continue
            val win = white.submat(Rect(x0, y0, x1 - x0, y1 - y0))
            val res2 = Mat()
            try {
                Imgproc.matchTemplate(win, ft, res2, Imgproc.TM_CCOEFF_NORMED)
                val f = Core.minMaxLoc(res2)
                if (f.maxVal >= ICON_TH) {
                    cands.add(Icon(key, x0 + f.maxLoc.x.toInt(), y0 + f.maxLoc.y.toInt(), ft.cols(), ft.rows(), f.maxVal))
                }
            } finally { res2.release(); win.release() }
        }
        if (cands.isEmpty()) return cands
        // 같은 자리에 두 아이콘이 잡히면 (공증 칼 모양이 공속 아이콘에도 비슷하게 맞는다) 점수 높은 쪽만
        val sorted = cands.sortedByDescending { it.score }
        val kept = ArrayList<Icon>()
        for (ic in sorted) {
            val clash = kept.any { abs(it.x - ic.x) < ic.w * 0.6 && abs(it.y - ic.y) < ic.h * 0.6 }
            if (!clash) kept.add(ic)
        }
        // 한 줄에 있어야 한다 — 다른 아이콘들과 높이가 많이 다르면 (게임 속 그림에 잘못 맞음) 뺀다
        if (kept.size >= 2) {
            val ys = kept.map { it.y }.sorted()
            val mid = ys[ys.size / 2]
            val tol = max(6, (12 * scale).roundToInt())
            return kept.filter { abs(it.y - mid) <= tol }
        }
        return kept
    }

    /** 아이콘 아래 칸의 숫자를 읽는다 — 못 읽으면 null */
    private fun readNumber(fill: Mat, ic: Icon, scale: Double): String? {
        val cx = ic.x + ic.w / 2.0
        val bx0 = (cx - 40 * scale).roundToInt().coerceIn(0, fill.cols())
        val bx1 = (cx + 40 * scale).roundToInt().coerceIn(0, fill.cols())
        // 숫자 칸 — 아이콘 아래 (배율이 조금 어긋나도 글자가 잘리지 않게 위아래로 넉넉히)
        val by0 = (ic.y + 31 * scale).roundToInt().coerceIn(0, fill.rows())
        val by1 = (by0 + 36 * scale).roundToInt().coerceIn(0, fill.rows())
        if (bx1 - bx0 < 8 || by1 - by0 < 8) return null
        val box = fill.submat(Rect(bx0, by0, bx1 - bx0, by1 - by0)).clone()
        try {
            val parts = segment(box, scale)
            if (parts.isEmpty()) return null
            val sb = StringBuilder()
            var worst = 1.0
            for (g in parts) {
                val (ch, sc) = classify(g)
                g.release()
                sb.append(ch); worst = min(worst, sc)
            }
            if (worst < GLYPH_TH) return null
            return sb.toString()
        } finally { box.release() }
    }

    /** 글자 칸에서 글자 하나하나를 떼어 낸다 (글자 높이만큼 자른 조각들, 왼쪽부터) */
    private fun segment(box: Mat, scale: Double): List<Mat> {
        val labels = Mat(); val stats = Mat(); val cents = Mat()
        try {
            val n = Imgproc.connectedComponentsWithStats(box, labels, stats, cents, 8, CvType.CV_32S)
            val minH = max(3, (5 * scale).roundToInt())
            val minArea = max(4, (6 * scale * scale).roundToInt())
            val tallH = max(6, (12 * scale).roundToInt())
            class C(val x: Int, val y: Int, val w: Int, val h: Int)
            val comps = ArrayList<C>()
            for (i in 1 until n) {
                val x = stats.get(i, Imgproc.CC_STAT_LEFT)[0].toInt()
                val y = stats.get(i, Imgproc.CC_STAT_TOP)[0].toInt()
                val w = stats.get(i, Imgproc.CC_STAT_WIDTH)[0].toInt()
                val h = stats.get(i, Imgproc.CC_STAT_HEIGHT)[0].toInt()
                val a = stats.get(i, Imgproc.CC_STAT_AREA)[0].toInt()
                if (h >= minH && a >= minArea) comps.add(C(x, y, w, h))
            }
            val tall = comps.filter { it.h >= tallH }
            if (tall.isEmpty()) return emptyList()
            val top = median(tall.map { it.y })
            val bot = median(tall.map { it.y + it.h })
            val band = max(1, bot - top)
            // 글자 높이 띠에 걸친 조각만 (아이콘 끝·MAX 표시 같은 것은 뺀다)
            val keep = ArrayList<IntArray>()
            for (c in comps) {
                val ov = min(bot, c.y + c.h) - max(top, c.y)
                if (ov >= 0.5 * min(band, c.h) && c.h <= band * 1.3) keep.add(intArrayOf(c.x, c.x + c.w))
            }
            keep.sortBy { it[0] }
            // 가로로 겹치는 조각은 한 글자 (% 는 동그라미 둘 + 빗금)
            val merged = ArrayList<IntArray>()
            for (k in keep) {
                val last = merged.lastOrNull()
                if (last != null && k[0] <= last[1] - 1) last[1] = max(last[1], k[1]) else merged.add(intArrayOf(k[0], k[1]))
            }
            if (merged.isEmpty()) return emptyList()
            // 가운데 덩어리만 — 옆 칸 숫자가 살짝 들어와도 버린다
            val mid = box.cols() / 2.0
            var ci = 0; var bestD = Double.MAX_VALUE
            for ((i, m) in merged.withIndex()) {
                val d = if (m[0] <= mid && mid <= m[1]) 0.0 else min(abs(m[0] - mid), abs(m[1] - mid))
                if (d < bestD) { bestD = d; ci = i }
            }
            val gap = max(3, (7 * scale).roundToInt())
            var lo = ci; var hi = ci
            while (lo > 0 && merged[lo][0] - merged[lo - 1][1] <= gap) lo--
            while (hi < merged.size - 1 && merged[hi + 1][0] - merged[hi][1] <= gap) hi++
            val out = ArrayList<Mat>()
            for (i in lo..hi) {
                val a = merged[i][0]; val b = merged[i][1]
                if (b - a < 1 || bot - top < 2) continue
                out.add(box.submat(Rect(a, top, b - a, bot - top)).clone())
            }
            return out
        } finally { labels.release(); stats.release(); cents.release() }
    }

    /** 글자 한 조각이 0~9 · % 중 무엇인지 — (글자, 닮은 정도 0~1) */
    private fun classify(g: Mat): Pair<Char, Double> {
        val norm = Mat(); val f = Mat(); val diff = Mat()
        try {
            Imgproc.resize(g, norm, Size(GW.toDouble(), GH.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            norm.convertTo(f, CvType.CV_32F, 1.0 / 255.0)
            var best = '?'; var bs = -1.0
            for ((ch, t) in glyphs) {
                Core.absdiff(f, t, diff)
                val s = 1.0 - Core.mean(diff).`val`[0]
                if (s > bs) { bs = s; best = ch }
            }
            return best to bs
        } finally { norm.release(); f.release(); diff.release() }
    }

    private fun median(v: List<Int>): Int { val s = v.sorted(); return s[s.size / 2] }

    fun release() {
        for (m in masks.values) m.release()
        for ((_, m) in glyphs) m.release()
        for (m in fullTpl.values) m.release()
        for (m in coarseTpl.values) m.release()
        fullTpl.clear(); coarseTpl.clear()
    }

    companion object {
        /** 기준 게임 화면 가로 (뮤뮤 1080×1920) */
        const val REF_W = 1080.0
        /** 능력치 줄을 찾는 띠 (게임 화면 세로 비율) */
        const val BAND_TOP = 0.40
        const val BAND_BOTTOM = 0.97
        /** 돌아가며 맞춰 볼 아이콘 배율 (게임 화면 가로 기준 크기에 곱함) — v5.4 */
        private val FACTORS = doubleArrayOf(1.0, 0.85, 1.15, 0.72, 1.3)
        /** 고정할 때 둘레를 더 맞춰 보는 비율 */
        private val FINE = doubleArrayOf(0.90, 0.95, 1.05, 1.10)
        /** 고정한 배율로 이만큼 연달아 못 찾으면 다시 찾는다 (1초에 한 번 읽으니 약 30초) */
        private const val UNLOCK_AFTER = 30
        /** 대충 찾을 때 줄이는 비율 */
        const val COARSE = 0.5
        /** 대충 찾기 기준 (영상: 진짜 0.87 이상) */
        const val COARSE_TH = 0.62
        /** 원래 크기 확인 기준 (영상: 진짜 0.90 이상 · 다른 곳 최고 0.74) */
        const val ICON_TH = 0.82
        /** 글자 하나라도 이보다 덜 닮으면 그 칸은 못 읽은 것으로 (영상: 정답 최저 0.75) */
        const val GLYPH_TH = 0.72
        private const val GW = 14
        private const val GH = 20
        private const val CHARS = "0123456789%"

        /**
         * 자료를 읽어 만든다. open(경로) 는 assets 의 파일 내용을 돌려준다 (없으면 null).
         * 하나라도 빠지면 null (능력치 알림을 쓰지 않는다).
         */
        fun load(open: (String) -> ByteArray?): StatReader? {
            val masks = HashMap<String, Mat>()
            val glyphs = ArrayList<Pair<Char, Mat>>()
            try {
                for (st in StatTiers.ALL) {
                    val m = decodeGray(open("stat/${st.key}_mask.png")) ?: return null
                    val bin = Mat()
                    Imgproc.threshold(m, bin, 127.0, 255.0, Imgproc.THRESH_BINARY)
                    m.release()
                    masks[st.key] = bin
                }
                for (ch in CHARS) {
                    val name = if (ch == '%') "pct" else ch.toString()
                    val m = decodeGray(open("stat/d$name.png")) ?: return null
                    val sized = Mat()
                    if (m.cols() != GW || m.rows() != GH) {
                        Imgproc.resize(m, sized, Size(GW.toDouble(), GH.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
                    } else m.copyTo(sized)
                    m.release()
                    val f = Mat()
                    sized.convertTo(f, CvType.CV_32F, 1.0 / 255.0)
                    sized.release()
                    glyphs.add(ch to f)
                }
                return StatReader(masks, glyphs)
            } catch (_: Throwable) {
                for (m in masks.values) m.release()
                for ((_, m) in glyphs) m.release()
                return null
            }
        }

        private fun decodeGray(bytes: ByteArray?): Mat? {
            if (bytes == null || bytes.isEmpty()) return null
            val mb = MatOfByte(*bytes)
            try {
                val m = Imgcodecs.imdecode(mb, Imgcodecs.IMREAD_GRAYSCALE)
                return if (m.empty()) { m.release(); null } else m
            } finally { mb.release() }
        }

        /**
         * 화면 한 장(RGBA 바이트)에서 능력치 띠만 색 그대로, 원래 크기로 잘라 온다 (RGB 3채널).
         * buffer 의 위치는 건드리지 않는다 (복사본으로 읽는다).
         */
        fun bandFromRgba(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int,
                         x0: Int, x1: Int, y0: Int, y1: Int): Mat? {
            val ys = y0.coerceIn(0, height); val ye = y1.coerceIn(ys, height)
            val xs = x0.coerceIn(0, width); val xe = x1.coerceIn(xs, width)
            val rows = ye - ys; val cols = xe - xs
            if (rows < 16 || cols < 64) return null
            val len = cols * 4
            val bytes = ByteArray(rows * len)
            val dup = buffer.duplicate()
            for (r in 0 until rows) {
                val pos = (ys + r) * rowStride + xs * 4
                if (pos + len > dup.limit()) return null
                dup.position(pos)
                dup.get(bytes, r * len, len)
            }
            val rgba = Mat(rows, cols, CvType.CV_8UC4)
            rgba.put(0, 0, bytes)
            val rgb = Mat()
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            rgba.release()
            return rgb
        }
    }
}
