package tv.gapja.monitor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import tv.gapja.monitor.core.StatTiers
import kotlin.math.max
import kotlin.math.min

/**
 * v6.0 능력치 숫자 알림 (개발자용).
 *
 * 능력치 구간 알림(MP3 · TTS)이 울릴 때 지금 읽은 숫자를 아이콘과 함께 한 번 띄우고 부드럽게 사라진다.
 *   • 아이콘 + 큰 숫자만 (능력치 이름 글자 없음). 목표에 닿은 숫자는 금색.
 *   • 공증 터짐은 같은 자리에 빨간 "-250%" (떨어진 만큼).
 *   • 한 자리에서만 보여 준다 — 여러 개가 한꺼번에 오면 차례로 (뒤에 기다리는 게 있으면 앞의 것은 짧게 보여 주고 넘긴다).
 *   • [위치조절] 중에는 점선 상자 · 모서리 점 4개 · 예시 숫자. 상자를 끌면 이동, 모서리 점으로 크기 (OverlayService 가 창을 움직인다).
 */
class StatPopView(ctx: Context) : View(ctx) {

    /** 띄울 숫자 한 개 — kind: KIND_WHITE / KIND_GOLD / KIND_RED */
    class Pop(val key: String, val text: String, val kind: Int)

    private class Live(val pop: Pop, val start: Long, var holdUntil: Long) {
        var fadeStart = -1L
    }

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val icons: Map<String, Bitmap?> = StatTiers.ALL.associate { st ->
        st.key to try { ctx.assets.open("stat/${st.key}.png").use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }
    }

    /** 창 둘레 여백 (상자 = 창 안쪽에서 margin 만큼 들어간 곳) */
    var margin = 0f
        set(v) { field = v; invalidate() }

    var editing = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /** 조절 중 위쪽 이름표 */
    var label: String = "능력치 숫자"

    /** 띄울 것이 다 끝났을 때 (창을 떼려고) */
    var onIdle: (() -> Unit)? = null

    private val queue = ArrayDeque<Pop>()
    private var cur: Live? = null
    private var leaving: Live? = null

    /** 보여 주는 중이거나 기다리는 숫자가 있는지 */
    val busy: Boolean get() = cur != null || leaving != null || queue.isNotEmpty()

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#D9141C26") }
    private val cardLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.LEFT
    }
    private val textStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF101014"); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.LEFT
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND
    }
    private val editColor = Color.parseColor("#3498DB")
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = editColor; strokeWidth = dp(2f)
        pathEffect = DashPathEffect(floatArrayOf(dp(7f), dp(5f)), 0f)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = editColor }
    private val handleRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = dp(1.5f)
    }
    private val pillFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#F0101A24") }
    private val pillLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1.5f); color = editColor }
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = dp(12f); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }

    private fun now() = SystemClock.uptimeMillis()

    /** 숫자 하나를 띄운다 (보여 주는 중이면 차례를 기다린다) */
    fun push(p: Pop) {
        val t = now()
        // 같은 능력치가 이미 기다리면 새 숫자로 바꾼다
        queue.removeAll { it.key == p.key && it.kind == p.kind }
        queue.addLast(p)
        while (queue.size > MAX_QUEUE) queue.removeFirst()
        val c = cur
        if (c == null) startNext(t)
        else if (c.fadeStart < 0) c.holdUntil = min(c.holdUntil, max(t, c.start + POP_MS + QUICK_HOLD_MS))
        postInvalidateOnAnimation()
    }

    /** 보여 주는 숫자를 모두 지운다 */
    fun clear() {
        queue.clear(); cur = null; leaving = null
        invalidate()
    }

    private fun startNext(t: Long) {
        val p = queue.removeFirstOrNull() ?: run { cur = null; return }
        val hold = if (queue.isNotEmpty()) QUICK_HOLD_MS else HOLD_MS
        cur = Live(p, t, t + POP_MS + hold)
    }

    /** 상자 (창 안 좌표) */
    fun boxRect(): RectF = RectF(margin, margin, width - margin, height - margin)

    private fun corners(): List<Pair<Float, Float>> {
        val b = boxRect()
        return listOf(b.left to b.top, b.right to b.top, b.left to b.bottom, b.right to b.bottom)
    }

    /** 누른 곳이 어느 모서리 점인지 — 0 왼위 · 1 오른위 · 2 왼아래 · 3 오른아래 · -1 없음(= 이동) */
    fun hitCorner(x: Float, y: Float): Int {
        if (!editing) return -1
        val r = dp(28f)
        var best = -1; var bestD = Float.MAX_VALUE
        for ((i, p) in corners().withIndex()) {
            val dx = x - p.first; val dy = y - p.second
            val d = dx * dx + dy * dy
            if (kotlin.math.abs(dx) < r && kotlin.math.abs(dy) < r && d < bestD) { best = i; bestD = d }
        }
        return best
    }

    override fun onDraw(canvas: Canvas) {
        val b = boxRect()
        if (b.width() <= 4f || b.height() <= 4f) return
        if (editing) {
            drawPop(canvas, b, SAMPLE, 1f, 1f, 0f)
            canvas.drawRoundRect(b, dp(10f), dp(10f), boxPaint)
            for (p in corners()) {
                canvas.drawCircle(p.first, p.second, dp(8f), handlePaint)
                canvas.drawCircle(p.first, p.second, dp(8f), handleRim)
            }
            val tw = pillText.measureText(label)
            val ph = dp(22f)
            val cy = b.top
            val pill = RectF(b.centerX() - tw / 2f - dp(9f), cy - ph / 2f, b.centerX() + tw / 2f + dp(9f), cy + ph / 2f)
            canvas.drawRoundRect(pill, ph / 2f, ph / 2f, pillFill)
            canvas.drawRoundRect(pill, ph / 2f, ph / 2f, pillLine)
            val fm = pillText.fontMetrics
            canvas.drawText(label, pill.centerX(), pill.centerY() - (fm.ascent + fm.descent) / 2f, pillText)
            return
        }
        val t = now()
        // 지금 숫자: 다 보여 줬으면 흐려지기 시작 · 기다리는 숫자가 있으면 바로 다음 숫자가 튀어나온다
        cur?.let { c ->
            if (c.fadeStart < 0 && t >= c.holdUntil) {
                c.fadeStart = t
                leaving = c
                startNext(t)
            }
        }
        leaving?.let { l -> if (t - l.fadeStart >= FADE_MS) leaving = null }
        leaving?.let { l ->
            val f = ((t - l.fadeStart).toFloat() / FADE_MS).coerceIn(0f, 1f)
            val e = f * f * (3f - 2f * f)
            drawPop(canvas, b, l.pop, 1f - e, 1f - 0.05f * e, -b.height() * DRIFT * e)
        }
        cur?.let { c ->
            if (c.fadeStart < 0) {
                val f = ((t - c.start).toFloat() / POP_MS).coerceIn(0f, 1f)
                drawPop(canvas, b, c.pop, min(1f, f * 1.6f), backOut(f), 0f)
            }
        }
        if (busy) postInvalidateOnAnimation()
        else post { if (!busy && !editing) onIdle?.invoke() }   // 그리는 중에 창을 떼지 않도록 한 박자 뒤에
    }

    /** 0.6 → 살짝 넘쳤다가 1 (튀어나오는 느낌) */
    private fun backOut(f: Float): Float {
        val s = 1.9f
        val x = f - 1f
        val k = 1f + x * x * ((s + 1f) * x + s)
        return 0.6f + 0.4f * k
    }

    /** 카드 하나 — 아이콘 + 숫자 (상자 안 가운데, 상자보다 넓으면 줄인다) */
    private fun drawPop(canvas: Canvas, b: RectF, p: Pop, alpha: Float, scale: Float, dy: Float) {
        if (alpha <= 0.01f) return
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        var h = b.height() * 0.92f
        var ts = h * 0.60f
        textFill.textSize = ts
        var tw = textFill.measureText(p.text)
        var isz = h * 0.70f
        var pad = h * 0.18f; var gap = h * 0.10f
        var cw = pad + isz + gap + tw + pad
        if (cw > b.width()) {
            val k = b.width() / cw
            h *= k; ts *= k; isz *= k; pad *= k; gap *= k; tw *= k; cw = b.width()
            textFill.textSize = ts
        }
        val cx = b.centerX(); val cy = b.centerY() + dy
        canvas.save()
        canvas.scale(scale, scale, cx, cy)
        val card = RectF(cx - cw / 2f, cy - h / 2f, cx + cw / 2f, cy + h / 2f)
        cardPaint.alpha = (a * 0.85f).toInt()
        canvas.drawRoundRect(card, h * 0.28f, h * 0.28f, cardPaint)
        cardLine.strokeWidth = max(dp(1.2f), h * 0.035f)
        cardLine.color = when (p.kind) {
            KIND_RED -> RED
            KIND_GOLD -> GOLD
            else -> Color.parseColor("#80FFFFFF")
        }
        cardLine.alpha = (a * if (p.kind == KIND_WHITE) 0.5f else 0.9f).toInt()
        canvas.drawRoundRect(card, h * 0.28f, h * 0.28f, cardLine)
        val ix = card.left + pad; val iy = cy - isz / 2f
        icons[p.key]?.let { bmp ->
            bmpPaint.alpha = a
            canvas.drawBitmap(bmp, null, RectF(ix, iy, ix + isz, iy + isz), bmpPaint)
        }
        val tx = ix + isz + gap
        val fm = textFill.fontMetrics
        val ty = cy - (fm.ascent + fm.descent) / 2f
        textStroke.textSize = ts
        textStroke.strokeWidth = max(dp(2f), ts * 0.14f)
        textStroke.alpha = a
        textFill.color = when (p.kind) {
            KIND_RED -> RED
            KIND_GOLD -> GOLD
            else -> Color.WHITE
        }
        textFill.alpha = a
        canvas.drawText(p.text, tx, ty, textStroke)
        canvas.drawText(p.text, tx, ty, textFill)
        canvas.restore()
    }

    companion object {
        const val KIND_WHITE = 0
        const val KIND_GOLD = 1
        const val KIND_RED = 2

        /** 튀어나오는 시간 · 보여 주는 시간 · 흐려지는 시간 */
        const val POP_MS = 260L
        const val HOLD_MS = 1500L
        /** 뒤에 기다리는 숫자가 있을 때 보여 주는 시간 */
        const val QUICK_HOLD_MS = 650L
        const val FADE_MS = 700L
        /** 흐려지면서 위로 떠오르는 정도 (상자 높이 대비) */
        const val DRIFT = 0.22f
        private const val MAX_QUEUE = 4

        private val GOLD = Color.parseColor("#FFFFC72C")
        private val RED = Color.parseColor("#FFFF4D4D")

        /** 위치조절 때 보여 줄 예시 */
        val SAMPLE = Pop("bang", "420", KIND_WHITE)
    }
}
