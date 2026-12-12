package tv.gapja.monitor.core

import kotlin.math.max
import kotlin.math.min

/**
 * 회전 · 겹침 스타일 보스 사진의 크기 · 간격 계산 (v6.0) — 안드로이드를 쓰지 않는 순수 계산.
 *
 * [위치조절] 에서 네 모서리 점으로 정한 상자(가로 w × 세로 h) 안에 한 줄로 놓는다.
 *   • 세로가 길면 세로 줄(지난 보스는 위), 가로가 길면 가로 줄(지난 보스는 왼쪽) — 두 줄은 없다
 *   • 원 크기 = 상자 두께(짧은 변). 네모에 가까워도 원이 너무 커지지 않게 긴 변의 1/3.2 까지만
 *   • 겹침 = [세부설정] 의 '겹침 정도' 막대 (상자 크기와 상관없음, 0% = 딱 붙음 ~ 60% = 많이 겹침)
 *   • 보이는 칸 수 = 상자 길이(긴 변)에 들어가는 만큼, 최대 [칸 수] — 넘치면 가장 오래된 보스부터 숨김
 *
 *   회전 스타일: 가운데 원 = 기준 크기, 지난 보스는 칸마다 0.75 · 0.64 · 0.55 · 0.48 · 0.43 · 0.39 배, 점점 흐리게
 *   겹침 스타일: 가운데 원 = 기준 크기의 0.92 배(회전보다 아주 살짝 작게), 나머지는 모두 0.75 배로 같고 진하기만 조금씩
 */
object WheelGeom {

    /** 한쪽 최대 칸 수 */
    const val MAX = 6

    val WHEEL_SIZES = floatArrayOf(0.75f, 0.64f, 0.55f, 0.48f, 0.43f, 0.39f)
    val WHEEL_ALPHAS = floatArrayOf(0.96f, 0.84f, 0.72f, 0.60f, 0.50f, 0.42f)
    const val STACK_CENTER = 0.92f
    const val STACK_OTHER = 0.75f
    val STACK_ALPHAS = floatArrayOf(0.96f, 0.90f, 0.84f, 0.78f, 0.72f, 0.66f)

    /** 겹침 정도 기본값 (%) — 회전 26% (예전 0.74 간격과 같음) · 겹침 36% */
    const val WHEEL_OVERLAP_DEF = 26
    const val STACK_OVERLAP_DEF = 36
    const val OVERLAP_MAX = 60

    /** 원 크기를 긴 변의 이 비율로 넘지 않게 */
    const val LEN_CAP = 3.2f

    /**
     * @param vertical 세로 줄인지
     * @param d0 가운데 원 지름
     * @param sizes 1~6칸 지름
     * @param offsets 1~6칸 가운데에서의 거리 (원 가운데끼리)
     * @param alphas 1~6칸 진하기
     * @param nfit 상자 길이에 들어가는 칸 수 (최대 maxSide)
     */
    class Geo(
        val vertical: Boolean,
        val d0: Float,
        val sizes: FloatArray,
        val offsets: FloatArray,
        val alphas: FloatArray,
        val nfit: Int
    ) {
        fun size(pos: Int): Float = if (pos <= 0) d0 else sizes[min(pos, MAX) - 1]
        fun offset(pos: Int): Float = if (pos <= 0) 0f else offsets[min(pos, MAX) - 1] +
            (if (pos > MAX) (pos - MAX) * sizes[MAX - 1] else 0f)
        fun alpha(pos: Int): Float = if (pos <= 0) 1f else alphas[min(pos, MAX) - 1]
    }

    /** 원 크기 기준 (상자 두께에서 여백을 뺀 것, 긴 변의 1/3.2 까지) */
    fun base(w: Float, h: Float, pad: Float): Float =
        max(1f, min(min(w, h) - 2f * pad, max(w, h) / LEN_CAP))

    fun compute(stack: Boolean, w: Float, h: Float, pad: Float, overlapPct: Int, maxSide: Int): Geo {
        val vertical = h >= w
        val l = max(w, h)
        val b = base(w, h, pad)
        val (d0, sizes, offs) = layout(stack, b, overlapPct)
        val side = maxSide.coerceIn(0, MAX)
        var n = 0
        for (i in 0 until side) {
            if (offs[i] + sizes[i] / 2f + pad <= l / 2f + 0.5f) n = i + 1 else break
        }
        return Geo(vertical, d0, sizes, offs, if (stack) STACK_ALPHAS else WHEEL_ALPHAS, n)
    }

    /** 이 칸 수(n)가 다 들어가는 상자 길이 — 처음 상자 · 칸 수를 바꿨을 때 */
    fun lengthFor(stack: Boolean, base: Float, pad: Float, overlapPct: Int, n: Int): Float {
        val (d0, sizes, offs) = layout(stack, base, overlapPct)
        val k = n.coerceIn(0, MAX)
        val reach = if (k == 0) d0 / 2f else offs[k - 1] + sizes[k - 1] / 2f
        return 2f * (reach + pad)
    }

    private fun layout(stack: Boolean, b: Float, overlapPct: Int): Triple<Float, FloatArray, FloatArray> {
        val d0 = if (stack) b * STACK_CENTER else b
        val sizes = FloatArray(MAX) { i -> if (stack) b * STACK_OTHER else b * WHEEL_SIZES[i] }
        val k = 1f - overlapPct.coerceIn(0, OVERLAP_MAX) / 100f
        val offs = FloatArray(MAX)
        var o = 0f
        var prev = d0
        for (i in 0 until MAX) {
            o += (prev / 2f + sizes[i] / 2f) * k
            offs[i] = o
            prev = sizes[i]
        }
        return Triple(d0, sizes, offs)
    }
}
