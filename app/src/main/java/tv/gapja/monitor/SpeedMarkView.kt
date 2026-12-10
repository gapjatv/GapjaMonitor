package tv.gapja.monitor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * 게임 배속 버튼(▶ x2) 둘레에 그리는 1X / 2X 표시 (v5.7).
 *
 *   • 1배속: 흰 고리 + 흰 바탕 "1X"   • 2배속: 연한 하늘색 고리 + 하늘색 바탕 "2X"
 *   • 가운데는 비워 둔다 — 화면을 찍어서 게임 버튼 색을 읽기 때문에, 게임 버튼을 덮으면 배속을 못 읽는다.
 *     그래서 게임 버튼 바로 바깥을 감싸는 고리와, 아래쪽에 걸친 작은 이름표에 1X/2X 를 쓴다.
 *   • 손가락은 그대로 통과해서 게임 버튼이 눌린다 (위치조절 중에만 끌어서 옮기고 크기를 바꾼다).
 *
 * 창은 정사각형이고, 창 가운데 = 게임 버튼 가운데. btnR 은 게임 버튼 반지름(px).
 */
class SpeedMarkView(ctx: Context) : View(ctx) {

    /** 1 또는 2 */
    var speed: Int = 2
        set(v) { if (field != v) { field = v; invalidate() } }
    /** 게임 버튼 반지름 (px) */
    var btnR: Float = 40f
        set(v) { if (field != v) { field = v; invalidate() } }
    /** 굵기·이름표 배율 (위치조절에서 늘렸다 줄임) */
    var markScale: Float = 1f
        set(v) { if (field != v) { field = v; invalidate() } }
    /** 위치조절 중이면 점선 테두리와 크기 손잡이를 그린다 */
    var editing: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }

    private val dens = resources.displayMetrics.density

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#99000000")
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#AA000000")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#FF5DADE2")
        pathEffect = DashPathEffect(floatArrayOf(10f, 7f), 0f)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF5DADE2") }
    private val handleEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE
    }
    private val rect = RectF()

    /** 고리 안쪽 반지름 (게임 버튼 바로 바깥 — 버튼 색을 읽는 곳을 가리지 않게) */
    private fun innerR() = btnR * INNER_K
    /** 고리 굵기 */
    private fun thick() = max(dens * 3f, btnR * THICK_K * markScale)
    private fun badgeH() = max(dens * 14f, btnR * BADGE_H_K * markScale)
    private fun badgeW() = badgeH() * 1.75f

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val sky = speed >= 2
        val main = if (sky) Color.parseColor("#FF87CEFA") else Color.WHITE
        val t = thick()
        val rMid = innerR() + t / 2f
        // 고리 (바깥·안쪽에 얇은 어두운 테두리로 어느 바탕에서도 보이게)
        edgePaint.strokeWidth = t + dens * 2f
        c.drawCircle(cx, cy, rMid, edgePaint)
        ringPaint.color = main
        ringPaint.strokeWidth = t
        c.drawCircle(cx, cy, rMid, ringPaint)
        // 아래쪽 이름표 "1X" / "2X"
        val bh = badgeH(); val bw = badgeW()
        val by = cy + badgeCenter(btnR, t, bh)
        rect.set(cx - bw / 2f, by - bh / 2f, cx + bw / 2f, by + bh / 2f)
        badgePaint.color = main
        c.drawRoundRect(rect, bh / 2f, bh / 2f, badgePaint)
        badgeEdge.strokeWidth = max(1f, dens * 1f)
        c.drawRoundRect(rect, bh / 2f, bh / 2f, badgeEdge)
        textPaint.color = if (sky) Color.parseColor("#FF0B2545") else Color.parseColor("#FF1B2631")
        textPaint.textSize = bh * 0.72f
        val fm = textPaint.fontMetrics
        c.drawText(if (sky) "2X" else "1X", cx, by - (fm.ascent + fm.descent) / 2f, textPaint)
        if (editing) {
            dashPaint.strokeWidth = dens * 1.5f
            val m = dens * 2f
            c.drawRect(m, m, width - m, height - m, dashPaint)
            val hr = handleR()
            c.drawCircle(width - hr - m, height - hr - m, hr, handlePaint)
            handleEdge.strokeWidth = dens * 1.5f
            c.drawCircle(width - hr - m, height - hr - m, hr, handleEdge)
        }
    }

    /** 이름표 가운데 높이 — 이름표 윗변이 게임 버튼 바깥(반지름 × 1.04)보다 안으로 들어오지 않게 */
    private fun badgeCenter(r: Float, t: Float, bh: Float) = max(r * INNER_K + t * 0.55f, r * 1.04f + bh / 2f)

    private fun handleR() = max(dens * 9f, min(width, height) * 0.09f)

    /** 오른쪽 아래 크기 손잡이를 눌렀는지 */
    fun hitHandle(x: Float, y: Float): Boolean {
        val hr = handleR() * 2.2f
        return x >= width - hr && y >= height - hr
    }

    companion object {
        const val INNER_K = 1.06f
        const val THICK_K = 0.28f
        const val BADGE_H_K = 0.62f

        /** 이 크기의 표시를 다 담을 창 한 변 (px) */
        fun sideFor(btnR: Float, scale: Float, density: Float): Int {
            val t = max(density * 3f, btnR * THICK_K * scale)
            val bh = max(density * 14f, btnR * BADGE_H_K * scale)
            val reach = max(btnR * INNER_K + t * 0.55f, btnR * 1.04f + bh / 2f) + bh / 2f + density * 3f
            val ring = btnR * INNER_K + t + density * 3f
            return (2f * max(reach, ring) + density * 6f).toInt()
        }
    }
}
