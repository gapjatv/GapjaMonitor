package tv.gapja.monitor

import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 배속 버튼(▶ x2) 읽기 (v5.6) — 스크린샷을 등록하지 않아도 화면에서 1배속/2배속을 알아낸다.
 *
 * 인구수(19/32) 오른쪽의 동그란 ▶ x2 버튼:
 *   • 2배속 = 초록 테두리 + 하얀 ▶ x2
 *   • 1배속 = 어두운 회색 원 + 회색 ▶ x2
 * 버튼을 누른 뒤 시계 방향으로 도는 어두운 그림자(약 5초, 다시 못 누르는 시간)는 '새 배속'으로 이미 바뀐 상태다.
 *
 * 읽는 방법 (능력치 띠를 같이 쓴다 — 게임 화면 세로 40~97%, 색 그대로):
 *   ① 처음에는 띠 오른쪽 절반에서 ▶ x2 모양(밝고 색이 옅은 글자, assets/stat/speed_mask.png)을 찾는다.
 *      두 상태 모두 글자 모양이 같아서(하양/회색) 한 모양으로 찾고, 둘레 색으로 버튼이 맞는지 확인한 뒤 자리를 고정한다.
 *   ② 자리를 고정한 뒤에는 그 자리 둘레 원 안의 색만 본다:
 *      초록(색 진함) 이 충분히 있으면 2배속 / 초록이 없고 ▶ x2 모양 + 어두운 원이면 1배속 / 둘 다 아니면 '모름'.
 *   ③ 룰렛·카드·창이 버튼을 가리면 '모름' — 부르는 쪽이 마지막으로 확인한 배속을 그대로 쓴다.
 *   오래(약 1분) 버튼 모양이 안 보이면 자리를 다시 찾는다 (회전·창 크기 변경 등).
 *
 * 기준 크기는 뮤뮤 1080×1920 (게임 화면 가로 1080). 다른 크기면 scale = 게임 화면 가로 / 1080 으로 맞추고,
 * 핸드폰·태블릿처럼 버튼 크기가 조금 다르면 배율(1.0 · 0.85 · 1.15 · 0.72 · 1.3)을 1번에 하나씩 돌아가며 맞춰 본다.
 * 능력치 줄을 이미 찾았으면 그 배율부터 맞춰 본다.
 *
 * 안드로이드 화면 코드는 쓰지 않는다 (OpenCV 만).
 */
class SpeedReader private constructor(
    /** ▶ x2 모양 (기준 크기 48×72, 0/255, 가운데가 버튼 가운데) */
    private val mask: Mat
) {
    /** 고정한 배율 (null = 아직 찾는 중) */
    var lockedFactor: Double? = null
        private set
    /** 고정한 ▶ x2 자리 (띠 안 좌표, 원래 크기) */
    private var lockedRect: Rect? = null
    /** 마지막으로 찾은 버튼 가운데 높이 (띠 안 y) — 기록용 */
    var lastCenterY: Int = -1
        private set
    /** 마지막으로 찾은 버튼 가운데 가로 위치 (띠 안 x) — 기록용 */
    var lastCenterX: Int = -1
        private set
    /** 마지막 판정의 숫자들 (시험·기록용) */
    var lastShape = 0.0
        private set
    var lastGreen = 0.0
        private set
    var lastDark = 0.0
        private set

    private var rr = 0
    private var missCount = 0

    /** 다른 화면으로 바뀌었을 때 처음부터 다시 찾는다 */
    fun resetSearch() { lockedFactor = null; lockedRect = null; rr = 0; missCount = 0 }

    // 크기별로 줄인 모양 (scale 이 같으면 다시 만들지 않는다)
    private var cacheScale = -1.0
    private var fullTpl: Mat? = null
    private var coarseTpl: Mat? = null

    private fun prepare(scale: Double) {
        if (abs(scale - cacheScale) < 0.005 && fullTpl != null) return
        fullTpl?.release(); coarseTpl?.release()
        fullTpl = resized(mask, scale)
        coarseTpl = resized(mask, scale * COARSE)
        cacheScale = scale
    }

    private fun resized(m: Mat, s: Double): Mat {
        val w = max(6, (m.cols() * s).roundToInt())
        val h = max(6, (m.rows() * s).roundToInt())
        val out = Mat()
        Imgproc.resize(m, out, Size(w.toDouble(), h.toDouble()), 0.0, 0.0,
            if (s < 1.0) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
        Imgproc.threshold(out, out, 127.0, 255.0, Imgproc.THRESH_BINARY)
        return out
    }

    /**
     * 배속 버튼을 읽는다.
     * @param rgb 색 띠 (CV_8UC3, RGB 순서) — StatReader.bandFromRgba 로 자른 것
     * @param scale 게임 화면 가로 / 1080
     * @param hint 능력치 줄에서 찾은 배율 (없으면 null)
     * @return 2 = 2배속, 1 = 1배속, 0 = 모름 (가려짐·버튼 없음)
     */
    fun read(rgb: Mat, scale: Double, hint: Double? = null): Int {
        if (rgb.empty() || scale <= 0.1) return 0
        return try {
            if (lockedRect == null) search(rgb, scale, hint)
            val rect = lockedRect ?: return 0
            val f = lockedFactor ?: return 0
            val r = judge(rgb, rect, scale * f)
            if (r == 0 && lastShape < LOST_SHAPE) {
                if (++missCount >= UNLOCK_AFTER) resetSearch()
            } else missCount = 0
            r
        } catch (_: Throwable) { 0 }
    }

    /** 버튼 자리를 찾는다 (찾으면 lockedRect / lockedFactor 를 정한다) */
    private fun search(rgb: Mat, scale: Double, hint: Double?) {
        val w = rgb.cols(); val h = rgb.rows()
        val x0 = (w * SEARCH_LEFT).toInt()
        val sub = Mat(rgb, Rect(x0, 0, w - x0, h))
        val hsv = Mat(); val bright = Mat(); val small = Mat()
        try {
            Imgproc.cvtColor(sub, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, ICON_LO, ICON_HI, bright)
            Imgproc.resize(bright, small, Size(), COARSE, COARSE, Imgproc.INTER_AREA)
            // 이번에 맞춰 볼 배율: 능력치 줄 배율이 있으면 그것부터, 아니면 돌아가며
            val base = if (hint != null && rr % 2 == 0) hint else FACTORS[(rr / (if (hint != null) 2 else 1)) % FACTORS.size]
            rr++
            var best: Triple<Rect, Double, Double>? = null   // 자리, 점수, 배율
            for (k in doubleArrayOf(1.0) + FINE) {
                val f = base * k
                val found = findAt(bright, small, scale * f) ?: continue
                if (best == null || found.second > best.second + 0.005) best = Triple(found.first, found.second, f)
                if (k == 1.0 && found.second < ICON_TH) break   // 기준 배율에서 전혀 안 맞으면 둘레는 안 본다
            }
            val b = best ?: return
            val rect = Rect(b.first.x + x0, b.first.y, b.first.width, b.first.height)
            // 둘레 색으로 진짜 버튼인지 확인 (초록 테두리 또는 어두운 원)
            if (judge(rgb, rect, scale * b.third) == 0) return
            lockedRect = rect; lockedFactor = b.third; missCount = 0
        } finally {
            sub.release(); hsv.release(); bright.release(); small.release()
        }
    }

    /** 한 배율로 ▶ x2 모양을 찾는다 — 반으로 줄여 후보 3곳을 고르고, 원래 크기로 다시 맞춰 본다 */
    private fun findAt(bright: Mat, small: Mat, sc: Double): Pair<Rect, Double>? {
        prepare(sc)
        val ft = fullTpl ?: return null
        val ct = coarseTpl ?: return null
        if (small.cols() < ct.cols() + 2 || small.rows() < ct.rows() + 2) return null
        val res = Mat()
        try {
            Imgproc.matchTemplate(small, ct, res, Imgproc.TM_CCOEFF_NORMED)
            var best: Pair<Rect, Double>? = null
            repeat(3) {
                val mm = Core.minMaxLoc(res)
                if (mm.maxVal < COARSE_TH) return best
                val cx = (mm.maxLoc.x / COARSE).roundToInt()
                val cy = (mm.maxLoc.y / COARSE).roundToInt()
                val pad = max(6, (8 * sc).roundToInt())
                val got = refine(bright, ft, cx, cy, pad)
                if (got != null && got.second >= ICON_TH && (best == null || got.second > best!!.second)) best = got
                // 이 후보 둘레는 지우고 다음 후보
                val rx = max(0, mm.maxLoc.x.toInt() - ct.cols() / 2)
                val ry = max(0, mm.maxLoc.y.toInt() - ct.rows() / 2)
                val rw = min(res.cols() - rx, ct.cols())
                val rh = min(res.rows() - ry, ct.rows())
                if (rw > 0 && rh > 0) Mat(res, Rect(rx, ry, rw, rh)).setTo(Scalar(-1.0))
            }
            return best
        } finally { res.release() }
    }

    /** (x, y) 둘레 pad 안에서 원래 크기 모양을 다시 맞춘다 */
    private fun refine(bright: Mat, ft: Mat, x: Int, y: Int, pad: Int): Pair<Rect, Double>? {
        val sx = max(0, x - pad); val sy = max(0, y - pad)
        val ex = min(bright.cols(), x + ft.cols() + pad); val ey = min(bright.rows(), y + ft.rows() + pad)
        if (ex - sx < ft.cols() || ey - sy < ft.rows()) return null
        val win = Mat(bright, Rect(sx, sy, ex - sx, ey - sy))
        val res = Mat()
        try {
            Imgproc.matchTemplate(win, ft, res, Imgproc.TM_CCOEFF_NORMED)
            val mm = Core.minMaxLoc(res)
            return Rect(sx + mm.maxLoc.x.toInt(), sy + mm.maxLoc.y.toInt(), ft.cols(), ft.rows()) to mm.maxVal
        } finally { res.release() }
    }

    /**
     * 고정한 자리에서 배속을 판정한다.
     *   • 초록(색 진함) 비율 ≥ GREEN_ON → 2배속 (누른 직후 도는 그림자·창에 어둡게 가려져도 초록은 남는다)
     *   • 초록이 거의 없고, ▶ x2 모양이 보이고, 원 안이 어두운 회색이면 → 1배속
     *   • 초록이 전혀 없고 원 안이 거의 다 어두운데 ▶ x2 가 조금이라도 보이면 → 1배속 (1배속으로 바꾼 직후 그림자가 도는 중)
     *   • 그 밖 → 모름 (보스 등장 때 화면 전체가 어두워지면 ▶ x2 가 안 보여서 '모름' → 마지막 배속 유지)
     */
    private fun judge(rgb: Mat, rect: Rect, sc: Double): Int {
        prepare(sc)
        val ft = fullTpl ?: return 0
        val cx = rect.x + rect.width / 2
        val cy = rect.y + rect.height / 2
        val rad = max(8, (DISK_R * sc).roundToInt())
        val pad = max(4, (6 * sc).roundToInt())
        val half = max(rad, max(rect.width, rect.height) / 2 + pad)
        val sx = max(0, cx - half); val sy = max(0, cy - half)
        val ex = min(rgb.cols(), cx + half); val ey = min(rgb.rows(), cy + half)
        if (ex - sx < ft.cols() + 2 || ey - sy < ft.rows() + 2) { lastShape = 0.0; return 0 }
        val roi = Mat(rgb, Rect(sx, sy, ex - sx, ey - sy))
        val hsv = Mat(); val bright = Mat(); val green = Mat(); val dark = Mat(); val disk = Mat(); val tmp = Mat(); val res = Mat()
        try {
            Imgproc.cvtColor(roi, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, ICON_LO, ICON_HI, bright)
            // ▶ x2 모양이 얼마나 닮았나 (자리가 조금 흔들려도 괜찮게 둘레까지)
            Imgproc.matchTemplate(bright, ft, res, Imgproc.TM_CCOEFF_NORMED)
            val mm = Core.minMaxLoc(res)
            lastShape = if (mm.maxVal.isNaN()) 0.0 else mm.maxVal
            // 원 안의 색
            disk.create(hsv.rows(), hsv.cols(), org.opencv.core.CvType.CV_8UC1)
            disk.setTo(Scalar(0.0))
            Imgproc.circle(disk, Point((cx - sx).toDouble(), (cy - sy).toDouble()), rad, Scalar(255.0), -1)
            val area = max(1, Core.countNonZero(disk))
            Core.inRange(hsv, GREEN_LO, GREEN_HI, green)
            Core.bitwise_and(green, disk, tmp)
            lastGreen = Core.countNonZero(tmp).toDouble() / area
            Core.inRange(hsv, DARK_LO, DARK_HI, dark)
            Core.bitwise_and(dark, disk, tmp)
            lastDark = Core.countNonZero(tmp).toDouble() / area
            lastCenterX = cx; lastCenterY = cy
            return when {
                lastGreen >= GREEN_ON -> 2
                lastGreen < GREEN_OFF && lastShape >= SHAPE_1X && lastDark >= DARK_1X -> 1
                // 1배속으로 바꾼 직후: 시계 방향 그림자가 회색 버튼을 덮고 ▶ x2 가 조금씩 드러난다
                lastGreen < GREEN_OFF_SWEEP && lastShape >= SHAPE_SWEEP && lastDark >= DARK_SWEEP -> 1
                else -> 0
            }
        } finally {
            roi.release(); hsv.release(); bright.release(); green.release(); dark.release()
            disk.release(); tmp.release(); res.release()
        }
    }

    fun release() {
        mask.release(); fullTpl?.release(); coarseTpl?.release()
        fullTpl = null; coarseTpl = null
    }

    companion object {
        /** 띠의 이 비율부터 오른쪽만 찾는다 (버튼은 화면 오른쪽 아래) */
        const val SEARCH_LEFT = 0.45
        /** 판정에 쓰는 원 반지름 (기준 크기 px — 버튼 테두리 바깥 반지름 약 45) */
        const val DISK_R = 40.0
        /** ▶ x2 글자: 밝고(V≥100) 색이 옅은(S≤60) 곳 — 2배속은 하양, 1배속은 회색이라 둘 다 잡힌다 */
        private val ICON_LO = Scalar(0.0, 0.0, 100.0)
        private val ICON_HI = Scalar(180.0, 60.0, 255.0)
        /** 버튼 초록: 색상 68~96 · 색 진함 170 이상 · 너무 어둡지 않음 (바닥 청록은 진함 약 120 이라 빠진다) */
        private val GREEN_LO = Scalar(68.0, 170.0, 45.0)
        private val GREEN_HI = Scalar(96.0, 255.0, 255.0)
        /** 1배속 원: 어둡고(V<95) 색이 옅은(S<120) 곳 */
        private val DARK_LO = Scalar(0.0, 0.0, 0.0)
        private val DARK_HI = Scalar(180.0, 119.0, 94.0)
        /** 돌아가며 맞춰 볼 버튼 배율 */
        private val FACTORS = doubleArrayOf(1.0, 0.85, 1.15, 0.72, 1.3)
        /** 찾았을 때 둘레를 더 맞춰 보는 비율 */
        private val FINE = doubleArrayOf(0.95, 1.05, 0.90, 1.10)
        const val COARSE = 0.5
        const val COARSE_TH = 0.55
        /** 원래 크기 확인 기준 */
        const val ICON_TH = 0.78
        /** 판정 기준 */
        const val GREEN_ON = 0.06
        const val GREEN_OFF = 0.03
        const val SHAPE_1X = 0.60
        const val DARK_1X = 0.40
        const val GREEN_OFF_SWEEP = 0.01
        const val SHAPE_SWEEP = 0.30
        const val DARK_SWEEP = 0.85
        /** 모양이 이보다 덜 닮고 판정도 못 하면 '안 보임'으로 센다 */
        const val LOST_SHAPE = 0.40
        /** 이만큼 연달아 안 보이면 자리를 다시 찾는다 (1초에 한 번 읽으니 약 1분) */
        private const val UNLOCK_AFTER = 60

        /** 자료를 읽어 만든다. open(경로) 는 assets 의 파일 내용을 돌려준다 (없으면 null) */
        fun load(open: (String) -> ByteArray?): SpeedReader? {
            val bytes = open("stat/speed_mask.png") ?: return null
            val mb = MatOfByte(*bytes)
            try {
                val m = Imgcodecs.imdecode(mb, Imgcodecs.IMREAD_GRAYSCALE)
                if (m.empty()) { m.release(); return null }
                val bin = Mat()
                Imgproc.threshold(m, bin, 127.0, 255.0, Imgproc.THRESH_BINARY)
                m.release()
                return SpeedReader(bin)
            } catch (_: Throwable) {
                return null
            } finally { mb.release() }
        }
    }
}
