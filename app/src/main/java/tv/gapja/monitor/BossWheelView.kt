package tv.gapja.monitor

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator
import tv.gapja.monitor.core.WheelGeom
import tv.gapja.monitor.core.WheelPlan
import kotlin.math.max
import kotlin.math.min

/**
 * '회전 스타일' 보스 사진 (v5.8) — 지금 보스는 가운데 큰 원,
 * 지난 보스는 위로 한 칸씩 올라가며 작아지고 흐려지고, 위·아래 개수를 맞추려고 오래된 보스는
 * 돌아서 아래쪽(80R 예상 · 시공보스 아래)에서 나타나 올라온다. 자리 계산은 [WheelPlan].
 *
 *   • 원 안쪽 색 · 테두리는 기존 보스 사진 줄과 같다 (BossCircles, 흰 테두리, 시공보스 빨강)
 *   • 위·아래 같은 칸 번호면 크기 · 겹침 · 진하기가 같다
 *   • v5.9 글씨는 가운데 큰 원(지금 라운드, 예: 80R · 12시) · 시공보스('시공') · 80R 칸('예상'/'확정')에만 — 나머지는 사진만
 *   • v5.9 가운데 큰 원 테두리 = 위험 경보까지 남은 시간. 12시부터 시계 방향으로 줄어들고 다 없어지면 경보
 *     (태초 초록 · 침공 주황). 경보가 없는 보스는 테두리가 꽉 찬 채로 있다.
 *   • 보스가 바뀌면 0.48초 동안 부드럽게 옮겨 간다. 판이 끝나면 아래에서 위로 차례로 흐려지며 사라진다.
 *   • v6.0 두 가지 모양 — 회전 스타일(칸마다 작아짐) / 겹침 스타일(가운데만 크고 나머지는 같은 크기로 겹침, stack = true)
 *   • v6.0 [위치조절] 의 네 모서리 점으로 정한 상자 안에 한 줄로 놓는다 — 세로가 길면 세로 줄, 가로가 길면 가로 줄
 *     (가로 줄이면 지난 보스는 왼쪽, 예상 · 시공 · 돌아온 보스는 오른쪽). 크기 · 간격 계산은 [WheelGeom].
 *
 * 창(이 뷰) = 상자 + 둘레 여백(모서리 점 · 움직임이 잘리지 않게). 창 가운데 = 상자 가운데 = 가운데 큰 원의 가운데.
 */
class BossWheelView(ctx: Context) : View(ctx) {

    private val dens = resources.displayMetrics.density
    private fun dpf(v: Float) = v * dens

    private val circles = BossCircles(ctx)

    // ── v6.0 상자 · 모양 ──
    /** 겹침 스타일인지 (false = 회전 스타일) */
    var stack: Boolean = false
        private set
    /** 상자 가로 · 세로 (px) · 둘레 여백 */
    var boxW: Float = dpf(100f)
        private set
    var boxH: Float = dpf(400f)
        private set
    var margin: Float = dpf(20f)
        private set
    /** 지금 크기 · 간격 */
    var geo: WheelGeom.Geo = WheelGeom.compute(false, boxW, boxH, dpf(PAD_DP), WheelGeom.WHEEL_OVERLAP_DEF, 5)
        private set

    /** 상자 · 모양을 바꾼다 (바뀐 게 있을 때만 다시 계산) */
    fun setBox(stack: Boolean, w: Float, h: Float, margin: Float, overlapPct: Int, maxSide: Int) {
        val key = "$stack|$w|$h|$margin|$overlapPct|$maxSide"
        if (key == boxKey) return
        boxKey = key
        val wasVertical = geo.vertical
        val before = if (slots.isNotEmpty() && sweep == null) current().filter { it.a > 0.01f }.associateBy { it.key } else null
        this.stack = stack; boxW = w; boxH = h; this.margin = margin
        geo = WheelGeom.compute(stack, w, h, dpf(PAD_DP), overlapPct, maxSide)
        if (before != null && wasVertical != geo.vertical) {
            // 세로 줄 ⇄ 가로 줄로 바뀌면 지금 모습에서 새 자리로 부드럽게 옮겨 간다
            toMap = slots.associate { it.key to stateFor(it) }
            startMove(before)
        } else rebuildTargets()
        invalidate()
    }
    private var boxKey = ""

    /** 위치조절 중이면 점선 테두리와 크기 손잡이 */
    var editing: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /** v5.9: 가운데 큰 원 테두리 색 (태초 초록 · 침공 주황) */
    var centerColor: Int = GREEN
        set(v) { if (field != v) { field = v; invalidate() } }

    /**
     * v5.9: 그 보스의 위험 경보까지 남은 비율 — 1 = 방금 시작, 0 = 경보 지남, 음수 = 경보 타이머 없음(테두리 꽉 참).
     * 가운데 큰 원에만 쓴다.
     */
    var warnLeft: ((String) -> Float)? = null

    /** 화면에 그리는 한 원의 값 (x · y 는 창 가운데 기준) */
    private class St(val key: String, val boss: String, val label: String, val kind: Int,
                     val side: Int, val pos: Int, val x: Float, val y: Float, val d: Float, val a: Float) {
        /** 같은 값에서 자리 · 크기 · 진하기만 바꾼 것 */
        fun at(x: Float, y: Float, d: Float, a: Float, side: Int = this.side, pos: Int = this.pos, kind: Int = this.kind) =
            St(key, boss, label, kind, side, pos, x, y, d, a)
    }

    private var slots: List<WheelPlan.Slot> = emptyList()
    private var fromMap: Map<String, St> = emptyMap()
    private var toMap: Map<String, St> = emptyMap()
    private var t = 1f
    private var anim: ValueAnimator? = null

    // 판이 끝날 때 아래에서 위로 흐려지기
    private var sweep: List<St>? = null
    private var sweepT = 0f
    private var sweepAnim: ValueAnimator? = null
    private var sweepEnd: (() -> Unit)? = null

    /** 지금 무언가 그리는 중인지 (판이 끝나 흐려지는 중 포함) */
    val sweeping: Boolean get() = sweep != null

    // ── 크기 · 자리 ──
    private fun diam(pos: Int): Float = geo.size(pos)
    private fun offset(pos: Int): Float = geo.offset(pos)
    /** 줄 방향(세로 줄이면 y, 가로 줄이면 x)으로 m 만큼, 반대 방향은 0 */
    private fun axis(m: Float): Pair<Float, Float> = if (geo.vertical) Pair(0f, m) else Pair(m, 0f)
    /** 줄 방향 좌표 */
    private fun mainOf(s: St): Float = if (geo.vertical) s.y else s.x

    private fun stateFor(s: WheelPlan.Slot): St {
        val (x, y) = axis(s.side * offset(s.pos))
        val a = if (s.kind == WheelPlan.KIND_RING && s.pos > 0) geo.alpha(s.pos) else 1f
        return St(s.key, s.boss, s.label, s.kind, s.side, s.pos, x, y, diam(s.pos), a)
    }

    private fun rebuildTargets() {
        toMap = slots.associate { it.key to stateFor(it) }
        if (anim == null) fromMap = toMap
    }

    /** 지금 보여 줄 보스가 있는지 (판이 끝나 흐려지는 중이면 false) */
    val hasContent: Boolean get() = slots.isNotEmpty()

    /**
     * 새 자리로 바꾼다 (보스가 바뀔 때만 부드럽게 옮겨 간다 — 계속 돌지 않는다).
     * @param animate false 면 바로 옮긴다
     */
    fun update(newSlots: List<WheelPlan.Slot>, animate: Boolean = true) {
        if (sweep != null) cancelSweep()
        if (newSlots == slots) return
        // 움직이는 중이었으면 지금 보이는 모습에서 이어서 움직인다
        val now = current().filter { it.a > 0.01f }.associateBy { it.key }
        val old = anim; anim = null; old?.cancel()
        slots = newSlots
        toMap = newSlots.associate { it.key to stateFor(it) }
        if (!animate) { fromMap = toMap; t = 1f; invalidate(); return }
        startMove(now)
    }

    /** now(지금 보이는 모습)에서 toMap 으로 0.48초 동안 옮겨 간다 */
    private fun startMove(now: Map<String, St>) {
        val old = anim; anim = null; old?.cancel()
        fromMap = now
        t = 0f
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MOVE_MS
            interpolator = LinearInterpolator()
            addUpdateListener { if (anim === it) { t = it.animatedValue as Float; invalidate() } }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (anim === a) { anim = null; t = 1f; fromMap = toMap; invalidate() }
                }
            })
            start()
        }
    }

    /** 판이 끝났을 때: 아래쪽 원부터 위로 차례차례 흐려지며 사라진다 */
    fun sweepOut(onEnd: () -> Unit) {
        if (sweep != null) cancelSweep()
        val items = current().filter { it.a > 0.02f }
        val old = anim; anim = null; old?.cancel()
        slots = emptyList(); toMap = emptyMap(); fromMap = emptyMap(); t = 1f
        if (items.isEmpty()) { invalidate(); onEnd(); return }
        sweep = items.sortedByDescending { mainOf(it) }       // 아래(가로 줄이면 오른쪽)부터
        sweepEnd = onEnd
        val total = (items.size - 1) * SWEEP_STEP_MS + SWEEP_FADE_MS
        sweepT = 0f
        sweepAnim = ValueAnimator.ofFloat(0f, total.toFloat()).apply {
            duration = total
            interpolator = LinearInterpolator()
            addUpdateListener { if (sweepAnim === it) { sweepT = it.animatedValue as Float; invalidate() } }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (sweepAnim !== a) return
                    sweepAnim = null; sweep = null
                    val e = sweepEnd; sweepEnd = null
                    invalidate(); e?.invoke()
                }
            })
            start()
        }
    }

    private fun cancelSweep() {
        val old = sweepAnim
        sweepAnim = null; sweep = null; sweepEnd = null
        old?.cancel()
    }

    /** 지금 프레임의 값 (애니메이션 중이면 중간 값) */
    private fun current(): List<St> {
        val e = ease(t)
        val out = ArrayList<St>()
        val keys = LinkedHashSet<String>().apply { addAll(fromMap.keys); addAll(toMap.keys) }
        for (k in keys) {
            val a = fromMap[k]; val b = toMap[k]
            if (a != null && b != null) {
                if (a.side < 0 && b.side > 0 && b.kind == WheelPlan.KIND_RING) {
                    // 돌아가기: 위(가로 줄이면 왼쪽)로 빠지며 사라졌다가 → 아래 자리에서 올라오며 나타남
                    if (e < 0.5f) {
                        val u = e / 0.5f
                        val (tx, ty) = axis(-offset(a.pos + 1))
                        out.add(a.at(lerp(a.x, tx, u), lerp(a.y, ty, u), lerp(a.d, diam(a.pos + 1), u), a.a * (1 - u),
                            kind = b.kind))
                    } else {
                        val u = (e - 0.5f) / 0.5f
                        val (sx, sy) = axis(b.d * 0.8f * (1 - u))
                        out.add(b.at(b.x + sx, b.y + sy, b.d, b.a * u))
                    }
                } else {
                    out.add(b.at(lerp(a.x, b.x, e), lerp(a.y, b.y, e), lerp(a.d, b.d, e), lerp(a.a, b.a, e)))
                }
            } else if (b != null) {
                // 새로 나타남 — 가운데 보스는 작게 시작해서 커지고, 나머지는 살짝 미끄러지며
                if (b.kind == WheelPlan.KIND_CENTER) {
                    out.add(b.at(b.x, b.y, b.d * lerp(0.55f, 1f, e), b.a * e))
                } else {
                    val (sx, sy) = axis(b.side * dpf(10f) * (1 - e))
                    out.add(b.at(b.x + sx, b.y + sy, b.d, b.a * e))
                }
            } else if (a != null) {
                // 사라짐 — 위(가로 줄이면 왼쪽)로 조금 가며 흐려짐
                val (sx, sy) = axis(-dpf(12f) * e)
                out.add(a.at(a.x + sx, a.y + sy, a.d, a.a * (1 - e)))
            }
        }
        return out
    }

    // ── 그리기 ──
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#4D000000") }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#FF3498DB")
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF3498DB") }
    private val handleRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE }
    private val rf = RectF()

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        ringTicking = false
        val sw = sweep
        val list: List<St> = sw ?: current()
        // 먼 칸부터 그려서 가운데에 가까운 원이 위에 오게 (가운데 큰 원이 맨 위)
        val order = list.sortedWith(compareByDescending<St> { if (it.kind == WheelPlan.KIND_CENTER) -1 else it.pos }
            .thenBy { it.kind })
        for (s in order) {
            var a = s.a
            var x = s.x
            var y = s.y
            if (sw != null) {
                val i = sw.indexOf(s)
                val p = ((sweepT - i * SWEEP_STEP_MS) / SWEEP_FADE_MS).coerceIn(0f, 1f)
                a *= (1 - p)
                val (dx, dy) = axis(-dpf(16f) * p)
                x += dx; y += dy
            }
            if (a <= 0.01f || s.d < 4f) continue
            drawCircle(c, s, cx + x, cy + y, s.d, a)
        }
        if (editing) {
            // v6.0: 상자 점선 + 네 모서리 점 + 이름표
            val b = boxRect()
            dashPaint.strokeWidth = dpf(1.5f)
            c.drawRoundRect(b, dpf(12f), dpf(12f), dashPaint)
            handleRim.strokeWidth = dpf(1.5f)
            for ((hx, hy) in corners()) {
                c.drawCircle(hx, hy, dpf(9f), handlePaint)
                c.drawCircle(hx, hy, dpf(9f), handleRim)
            }
            val label = "보스 사진"
            textPaint.textSize = dpf(11f); textPaint.alpha = 255
            val tw = textPaint.measureText(label)
            val ph = dpf(20f)
            val py = b.top
            rf.set(b.centerX() - tw / 2f - dpf(8f), py - ph / 2f, b.centerX() + tw / 2f + dpf(8f), py + ph / 2f)
            pillPaint.color = Color.parseColor("#F0101A24")
            c.drawRoundRect(rf, ph / 2f, ph / 2f, pillPaint)
            val fm = textPaint.fontMetrics
            c.drawText(label, rf.centerX(), rf.centerY() - (fm.ascent + fm.descent) / 2f, textPaint)
        }
        // v5.9: 경보 테두리가 줄어드는 중이면 0.08초마다, 아니면 0.5초마다 다시 본다 (막 걸린 경보 타이머를 놓치지 않게)
        if (sw == null && hasContent && !editing && warnLeft != null) {
            postInvalidateDelayed(if (ringTicking) RING_TICK_MS else RING_IDLE_MS)
        }
    }

    private fun drawCircle(c: Canvas, s: St, cx: Float, cy: Float, d: Float, alpha: Float) {
        val r = d / 2f
        val ia = (alpha * 255).toInt().coerceIn(0, 255)
        shadowPaint.alpha = (ia * 0.30f).toInt()
        c.drawCircle(cx, cy + d * 0.02f, r + dpf(0.8f), shadowPaint)
        circles.get(s.boss, d.toInt())?.let { bmp ->
            bmpPaint.alpha = ia
            rf.set(cx - r, cy - r, cx + r, cy + r)
            c.drawBitmap(bmp, null, rf, bmpPaint)
        }
        if (s.kind == WheelPlan.KIND_CENTER) {
            drawCenterRing(c, s.boss, cx, cy, r, d, ia)
        } else {
            val (col, k, minW) = when (s.kind) {
                WheelPlan.KIND_SPECIAL -> Triple(RED, 0.06f, 2f)
                else -> Triple(Color.WHITE, 0.035f, 1.2f)
            }
            ringPaint.color = col
            ringPaint.alpha = ia
            ringPaint.strokeWidth = max(dpf(minW), d * k)
            c.drawCircle(cx, cy, r - ringPaint.strokeWidth / 2f, ringPaint)
        }
        // v5.9: 글씨는 가운데 큰 원(지금 라운드) · 시공보스 · 80R 칸에만. 나머지 보스는 사진만 보여 준다.
        if (s.label.isEmpty() || s.kind == WheelPlan.KIND_RING) return
        // 가운데는 12시, 아래쪽(시공 · 예상)은 6시 (위가 겹쳐 가리므로) — 아래쪽 글씨는 작게
        val fixed = s.kind == WheelPlan.KIND_80 || s.kind == WheelPlan.KIND_SPECIAL
        val fs = if (fixed) max(dpf(7.5f), d * 0.13f) else max(dpf(8.5f), d * 0.15f)
        textPaint.textSize = fs
        val tw = textPaint.measureText(s.label)
        val ph = fs * 1.32f
        val pw = tw + fs * 0.7f
        val down = s.side > 0
        val inset = ringPaint.strokeWidth + fs * 0.12f
        val py = if (down) cy + r - inset - ph / 2f else cy - r + inset + ph / 2f
        pillPaint.color = when (s.kind) {
            WheelPlan.KIND_SPECIAL -> Color.parseColor("#EBC0392B")
            WheelPlan.KIND_80 -> Color.parseColor("#F0101A24")
            else -> Color.parseColor("#A6000000")
        }
        pillPaint.alpha = (Color.alpha(pillPaint.color) * alpha).toInt()
        rf.set(cx - pw / 2f, py - ph / 2f, cx + pw / 2f, py + ph / 2f)
        c.drawRoundRect(rf, ph / 2f, ph / 2f, pillPaint)
        textPaint.alpha = ia
        val fm = textPaint.fontMetrics
        c.drawText(s.label, cx, py - (fm.ascent + fm.descent) / 2f, textPaint)
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    /** 이번 그리기에서 테두리가 줄어드는 중인 가운데 원이 있었는지 — 있으면 곧 다시 그린다 */
    private var ringTicking = false

    /**
     * 가운데 큰 원 테두리 (v5.9) — 위험 경보까지 남은 시간.
     * 12시에서 시작해 시계 방향으로 줄어들고, 지나간 자리는 어두운 바탕 고리만 남는다.
     */
    private fun drawCenterRing(c: Canvas, boss: String, cx: Float, cy: Float, r: Float, d: Float, ia: Int) {
        val sw = max(dpf(3f), d * 0.075f)
        val rr = r - sw / 2f
        val f = warnLeft?.invoke(boss) ?: -1f
        if (f < 0f) {
            // 경보 타이머가 없는 보스 — 테두리 꽉 참
            ringPaint.color = centerColor; ringPaint.alpha = ia; ringPaint.strokeWidth = sw
            c.drawCircle(cx, cy, rr, ringPaint)
            return
        }
        trackPaint.color = TRACK; trackPaint.alpha = (Color.alpha(TRACK) * ia / 255f).toInt()
        trackPaint.strokeWidth = sw
        c.drawCircle(cx, cy, rr, trackPaint)
        val left = f.coerceIn(0f, 1f)
        if (left > 0f) {
            arcPaint.color = centerColor; arcPaint.alpha = ia; arcPaint.strokeWidth = sw
            rf.set(cx - rr, cy - rr, cx + rr, cy + rr)
            if (left >= 0.999f) c.drawCircle(cx, cy, rr, arcPaint)
            else c.drawArc(rf, -90f + 360f * (1f - left), 360f * left, false, arcPaint)
            if (left < 1f) ringTicking = true
        }
    }

    /** 상자 (창 안 좌표) */
    private fun boxRect(): RectF {
        val cx = width / 2f; val cy = height / 2f
        return RectF(cx - boxW / 2f, cy - boxH / 2f, cx + boxW / 2f, cy + boxH / 2f)
    }

    /** 네 모서리 점 — 0 왼쪽 위 · 1 오른쪽 위 · 2 왼쪽 아래 · 3 오른쪽 아래 */
    private fun corners(): List<Pair<Float, Float>> {
        val b = boxRect()
        return listOf(Pair(b.left, b.top), Pair(b.right, b.top), Pair(b.left, b.bottom), Pair(b.right, b.bottom))
    }

    /** 모서리 점을 눌렀으면 그 번호 (0~3), 아니면 -1 */
    fun hitCorner(x: Float, y: Float): Int {
        var best = -1
        var bd = dpf(28f) * dpf(28f)
        corners().forEachIndexed { i, (hx, hy) ->
            val d = (x - hx) * (x - hx) + (y - hy) * (y - hy)
            if (d <= bd) { bd = d; best = i }
        }
        return best
    }

    companion object {
        /** 상자 안쪽 여백 (dp) — 테두리 · 그림자가 상자 밖으로 나가지 않게 */
        const val PAD_DP = 4f
        const val MOVE_MS = 480L
        const val SWEEP_STEP_MS = 55L
        const val SWEEP_FADE_MS = 320L
        private val GREEN = Color.parseColor("#FF2ECC71")
        private val RED = Color.parseColor("#FFE74C3C")
        /** 경보 테두리에서 지나간 자리 (어두운 바탕 고리) */
        private val TRACK = Color.parseColor("#B3101820")
        const val RING_TICK_MS = 80L
        const val RING_IDLE_MS = 500L

        private fun ease(x: Float) = x * x * (3 - 2 * x)
        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    }
}
