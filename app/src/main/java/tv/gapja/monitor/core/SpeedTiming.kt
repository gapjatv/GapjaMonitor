package tv.gapja.monitor.core

import kotlin.math.max
import kotlin.math.min

/**
 * 배속이 '언제' 바뀌었는지 정하는 계산 (v5.7) — 안드로이드·OpenCV 를 쓰지 않는 순수 계산.
 *
 * 화면에서 배속 버튼을 읽으면 아무리 빨라도 누른 순간보다 조금 늦게 안다.
 * 그 사이에 경보 타이머가 옛 배속으로 흘러서 경보가 빨라지거나 늦어지는 것을 막으려고,
 * '실제로 누른 시각' 을 추정해서 그때부터 새 배속으로 다시 계산하게 한다.
 *
 *   • 누른 뒤 도는 시계 방향 그림자가 보이면: 누른 시각 = 읽은 시각 − 걷힌 비율 × 5초 (±0.2초)
 *     → 그림자가 보이면 1번 읽은 것으로 바로 바꾼다.
 *   • 그림자가 없으면(이미 다 걷힘 = 누른 지 5초 넘음): 마지막으로 옛 배속을 본 때 ~ (지금 − 5초) 의 가운데
 *     → 2번 연달아 같으면 바꾼다.
 *   • 이번 판에 아직 옛 배속을 한 번도 못 봤으면: 처음부터 그 배속이었던 것으로 (0 = 판 처음부터)
 *   • 어느 경우든 마지막으로 옛 배속을 본 때보다 앞으로 가지 않는다.
 *
 * 시간 단위는 ms (SystemClock.elapsedRealtime 같은 계속 늘어나는 시계).
 */
class SpeedTiming(private val sweepMs: Long = 5000L) {

    /** 바뀐 배속 · 이전 배속 · 바뀐 시각(추정, 0 = 판 처음부터) */
    data class Change(val speed: Int, val old: Int, val at: Long, val bySweep: Boolean)

    /** 지금 쓰는 배속 */
    var current: Int = 2
        private set
    /** 마지막으로 지금 배속과 같은 걸 읽은 시각 (0 = 이번 판에 아직 없음) */
    var lastAgreeAt: Long = 0L
        private set

    private var cand = 0
    private var candN = 0
    private var candAt = 0L
    private var candSweep = false

    /** 새 판 시작 · 배속 고정을 바꿀 때 */
    fun reset(speed: Int) {
        current = speed; lastAgreeAt = 0L
        cand = 0; candN = 0; candAt = 0L; candSweep = false
    }

    /** 다른 방법(등록 사진 등)으로 배속을 바꿨을 때 — 지금부터 그 배속 */
    fun force(speed: Int, t: Long) {
        current = speed; lastAgreeAt = t
        cand = 0; candN = 0; candSweep = false
    }

    /**
     * 화면에서 읽은 결과를 넣는다.
     * @param got 2 = 2배속, 1 = 1배속, 0 = 모름(가려짐)
     * @param sweepFrac 누른 뒤 그림자가 걷힌 비율 0~1 (그림자 없으면 음수)
     * @param t 읽은 시각
     * @return 배속이 바뀌었으면 Change, 아니면 null
     */
    fun feed(got: Int, sweepFrac: Double, t: Long): Change? {
        if (got != 1 && got != 2) return null
        if (got == current) {
            lastAgreeAt = t
            cand = 0; candN = 0; candSweep = false
            return null
        }
        val est = estimate(sweepFrac, t)
        val sweep = sweepFrac >= 0.0
        if (got == cand) {
            candN++
            // 앞에서는 그림자를 못 봤는데 이번에 보이면 그 시각이 더 정확하다
            if (sweep && !candSweep) { candAt = est; candSweep = true }
        } else {
            cand = got; candN = 1; candAt = est; candSweep = sweep
        }
        // 그림자가 조금이라도 걷힌 게 보이면 1번으로, 아니면 2번 연달아 같아야
        val ok = candN >= 2 || sweepFrac > 0.0
        if (!ok) return null
        val ch = Change(got, current, candAt, candSweep)
        current = got; lastAgreeAt = t
        cand = 0; candN = 0; candSweep = false
        return ch
    }

    private fun estimate(sweepFrac: Double, t: Long): Long {
        val lo = lastAgreeAt
        var e = when {
            sweepFrac >= 0.0 -> t - (sweepFrac * sweepMs).toLong()
            lo <= 0L -> 0L
            else -> {
                val hi = t - sweepMs
                if (hi > lo) (lo + hi) / 2 else (lo + t) / 2
            }
        }
        if (lo > 0L) e = max(e, lo)
        return min(e, t)
    }

    companion object {
        /**
         * 경보 타이머 하나를 고친다: [from(=max(바뀐 시각, 타이머 시작)) ~ upTo] 동안은 옛 배속 대신 새 배속으로.
         * @return 더해야 할 '게임 안 시간'(초)
         */
        fun correction(change: Change, timerStart: Long, upTo: Long): Double {
            val from = max(change.at, timerStart)
            val dt = upTo - from
            if (dt <= 0L) return 0.0
            return (change.speed - change.old) * dt / 1000.0
        }
    }
}
