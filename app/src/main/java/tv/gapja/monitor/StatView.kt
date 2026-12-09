package tv.gapja.monitor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import tv.gapja.monitor.core.StatTiers
import kotlin.math.max
import kotlin.math.min

/**
 * 게임 위 능력치 창 (v5.3) — 방깍 · 공증 · 공속 · 마법회복 아이콘과 지금 숫자를 보여 준다.
 *
 * 80R 예상보스 창처럼 창 모양에 따라 가로 한 줄 → 2×2 → 세로 한 줄로 부드럽게 다시 배치되고,
 * [위치조절] 중에는 파란 테두리와 점 8개로 옮기고 크기를 바꾼다 (OverlayService 가 창을 움직인다).
 * 아직 못 읽은 능력치는 흐린 아이콘에 "–". 공증 터짐 때는 공증 숫자가 잠깐 빨갛게 바뀐다.
 * v5.5: 목표(기본 방깍 700 · 공증 1200 · 공속 120 · 마법회복 550) 이상이면 숫자가 금색.
 */
class StatView(ctx: Context) : View(ctx) {

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val icons: Map<String, Bitmap?> = StatTiers.ALL.associate { st ->
        st.key to try { ctx.assets.open("stat/${st.key}.png").use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }
    }

    private var values: Map<String, Int> = emptyMap()
    private var goals: Map<String, Int> = emptyMap()
    private var editing = false
    private var crashUntil = 0L

    /** 조절 중 위쪽 이름표 */
    var label: String = "능력치"

    private var cols = 0
    private val pad get() = dp(10f)
    private val gap get() = dp(4f)

    private class Cell(var x: Float, var y: Float, var d: Float)
    private var cells: List<Cell> = emptyList()
    private var snapNext = true

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = 110 }
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#B3141C26") }
    private val textFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }
    private val textStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF101014"); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND
    }
    private val editColor = Color.parseColor("#3498DB")
    private val editPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = editColor; strokeWidth = dp(2.5f)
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

    private val editTop get() = dp(12f)

    fun update(values: Map<String, Int>, editing: Boolean, crashUntil: Long, goals: Map<String, Int> = emptyMap()) {
        this.values = values; this.editing = editing; this.crashUntil = crashUntil; this.goals = goals
        invalidate()
    }

    /** 칸 하나 = 가로 d, 세로 d × CELL_H (아이콘 + 숫자) */
    private fun computeTargets(): List<FloatArray> {
        val n = StatTiers.ALL.size
        if (width <= 0 || height <= 0) return emptyList()
        val top = if (editing) editTop + dp(13f) else pad
        val iw = width - pad * 2; val ih = height - pad - top
        fun dFor(c: Int): Float {
            val rows = (n + c - 1) / c
            return min((iw - (c - 1) * gap) / c, ((ih - (rows - 1) * gap) / rows) / CELL_H)
        }
        var best = 1; var bestD = dFor(1)
        for (c in 2..n) {
            val dd = dFor(c)
            if (dd > bestD + 0.5f) { best = c; bestD = dd }
        }
        if (cols in 1..n) {
            val cd = dFor(cols)
            if (cd >= bestD * 0.96f) { best = cols; bestD = cd }
        }
        cols = best
        val d = max(dp(14f), bestD)
        val rows = (n + cols - 1) / cols
        val gridH = rows * d * CELL_H + (rows - 1) * gap
        val out = ArrayList<FloatArray>(n)
        for (i in 0 until n) {
            val r = i / cols; val c = i % cols
            val inRow = if (r == rows - 1) n - r * cols else cols
            val rowW = inRow * d + (inRow - 1) * gap
            out.add(floatArrayOf(
                pad + (iw - rowW) / 2f + c * (d + gap),
                top + (ih - gridH) / 2f + r * (d * CELL_H + gap),
                d
            ))
        }
        return out
    }

    private fun handlePoints(): List<Pair<Int, Pair<Float, Float>>> {
        val l = pad / 2f; val t = editTop
        val r = width - pad / 2f; val b = height - pad / 2f
        val cx = width / 2f; val cy = (t + b) / 2f
        val L = BossStripView.H_LEFT; val R = BossStripView.H_RIGHT
        val T = BossStripView.H_TOP; val B = BossStripView.H_BOTTOM
        return listOf(
            (L or T) to (l to t), T to (cx to t), (R or T) to (r to t),
            L to (l to cy), R to (r to cy),
            (L or B) to (l to b), B to (cx to b), (R or B) to (r to b)
        )
    }

    /** 누른 곳이 어느 조절 점인지 (없으면 0 = 창 옮기기) */
    fun hitHandle(x: Float, y: Float): Int {
        if (!editing) return 0
        val r = dp(24f)
        var best = 0; var bestDist = Float.MAX_VALUE
        for ((code, p) in handlePoints()) {
            val dx = x - p.first; val dy = y - p.second
            val dist = dx * dx + dy * dy
            if (kotlin.math.abs(dx) < r && kotlin.math.abs(dy) < r && dist < bestDist) { best = code; bestDist = dist }
        }
        return best
    }

    override fun onDraw(canvas: Canvas) {
        val t = computeTargets()
        var moving = false
        val now = SystemClock.uptimeMillis()
        if (t.isNotEmpty()) {
            if (snapNext || cells.size != t.size) {
                cells = t.map { Cell(it[0], it[1], it[2]) }
                snapNext = false
            }
            for ((i, tg) in t.withIndex()) {
                val c = cells[i]
                c.x = ease(c.x, tg[0]); c.y = ease(c.y, tg[1]); c.d = ease(c.d, tg[2])
                if (c.x != tg[0] || c.y != tg[1] || c.d != tg[2]) moving = true
            }
            for ((i, st) in StatTiers.ALL.withIndex()) {
                val c = cells[i]
                val d = c.d; val h = d * CELL_H
                canvas.drawRoundRect(RectF(c.x, c.y, c.x + d, c.y + h), d * 0.16f, d * 0.16f, cardPaint)
                val v = values[st.key]
                val icon = icons[st.key]
                val isz = d * 0.66f
                val ix = c.x + (d - isz) / 2f; val iy = c.y + d * 0.07f
                if (icon != null) canvas.drawBitmap(icon, null, RectF(ix, iy, ix + isz, iy + isz), if (v == null) dimPaint else bmpPaint)
                val text = if (v == null) "–" else "$v${if (st.pct) "%" else ""}"
                var ts = d * 0.31f
                textFill.textSize = ts
                val maxW = d * 0.94f
                val w = textFill.measureText(text)
                if (w > maxW) { ts *= maxW / w; textFill.textSize = ts }
                textStroke.textSize = ts
                textStroke.strokeWidth = max(dp(1.5f), ts * 0.16f)
                val crash = st == StatTiers.ATK && now < crashUntil
                val gold = StatTiers.reachedGoal(v, goals[st.key] ?: 0)
                textFill.color = when {
                    v == null -> Color.parseColor("#FF9AA5AE")
                    crash -> Color.parseColor("#FFFF4D4D")
                    gold -> GOLD
                    else -> Color.WHITE
                }
                val ty = c.y + h - d * 0.13f
                canvas.drawText(text, c.x + d / 2f, ty, textStroke)
                canvas.drawText(text, c.x + d / 2f, ty, textFill)
            }
        }
        if (editing) {
            canvas.drawRoundRect(RectF(pad / 2f, editTop, width - pad / 2f, height - pad / 2f), dp(10f), dp(10f), editPaint)
            for ((_, p) in handlePoints()) {
                canvas.drawCircle(p.first, p.second, dp(8f), handlePaint)
                canvas.drawCircle(p.first, p.second, dp(8f), handleRim)
            }
            val tw = pillText.measureText(label)
            val ph = dp(22f)
            val cy = editTop
            val pill = RectF(width / 2f - tw / 2f - dp(9f), cy - ph / 2f, width / 2f + tw / 2f + dp(9f), cy + ph / 2f)
            canvas.drawRoundRect(pill, ph / 2f, ph / 2f, pillFill)
            canvas.drawRoundRect(pill, ph / 2f, ph / 2f, pillLine)
            val fm = pillText.fontMetrics
            canvas.drawText(label, pill.centerX(), pill.centerY() - (fm.ascent + fm.descent) / 2f, pillText)
        }
        if (moving) postInvalidateOnAnimation()
        else if (now < crashUntil) postInvalidateDelayed(crashUntil - now + 30)
    }

    private fun ease(c: Float, t: Float): Float {
        val n = c + (t - c) * 0.30f
        return if (kotlin.math.abs(t - n) < 0.4f) t else n
    }

    companion object {
        /** 칸 세로 / 가로 */
        const val CELL_H = 1.42f

        /** 목표에 닿은 숫자 색 (v5.5) */
        private val GOLD = Color.parseColor("#FFFFC72C")

        /** 위치조절 때 보여 줄 예시 숫자 */
        val SAMPLE: Map<String, Int> = mapOf("bang" to 172, "atk" to 360, "aspd" to 30, "mana" to 231)
    }
}
