package tv.gapja.monitor.core

import kotlin.math.max
import kotlin.math.min

/**
 * '회전 스타일' 보스 사진 자리 정하기 (v5.8) — 안드로이드를 쓰지 않는 순수 계산.
 *
 *   • 지금 보스 = 가운데 큰 원
 *   • 지난 보스는 가운데에서 위로 한 칸씩 (최근 보스가 가운데 바로 위)
 *   • 위·아래 개수를 맞춘다: 가운데 아래에는 80R 예상(있으면) → 시공보스(있으면) → '돌아서 아래에서 올라온' 지난 보스.
 *     위 개수 = 아래 개수 (홀수면 위가 하나 더). 지난 보스가 3마리 이상(= 4번째 보스부터)일 때부터 아래로 돌아온다.
 *   • 아래로 돌아온 보스는 오래된 것일수록 가운데에 가깝다 (맨 위 → 돌아서 맨 아래로 나타나 위로 올라오는 순서).
 *   • 한쪽 최대 칸 수(maxSide, 4~6)를 넘으면 가장 오래된 보스부터 숨긴다.
 *
 * 칸 번호 pos 는 가운데에서 몇 번째인지 (1 = 가운데 바로 위/아래). 크기·겹침·진하기는 위·아래 같은 번호면 같다.
 */
object WheelPlan {

    /** 돌아가는 보스 하나 (메인보스·히든보스) — key 는 한 판 안에서 겹치지 않게 */
    data class Item(val key: String, val boss: String, val label: String)

    /**
     * 자리 하나.
     * @param side -1 = 위, 0 = 가운데, +1 = 아래
     * @param pos 가운데에서 몇 번째 칸 (가운데는 0)
     */
    data class Slot(val key: String, val boss: String, val side: Int, val pos: Int, val label: String, val kind: Int)

    const val KIND_RING = 0
    const val KIND_CENTER = 1
    const val KIND_80 = 2
    const val KIND_SPECIAL = 3

    /** 위·아래로 나눌 때 아래로 돌아오기 시작하는 지난 보스 수 (= 4번째 보스부터) */
    const val WRAP_FROM_PREV = 3

    /**
     * @param ring 인식 순서대로 (마지막 = 지금 보스)
     * @param r80 80R 예상/확정 보스 (없으면 null)
     * @param special 지금 시공보스 (없으면 null)
     * @param maxSide 한쪽 최대 칸 수 (4~6)
     */
    fun plan(ring: List<Item>, r80: Item?, special: Item?, maxSide: Int): List<Slot> {
        if (ring.isEmpty()) return emptyList()
        val side = maxSide.coerceIn(1, 12)
        val out = ArrayList<Slot>()
        val cur = ring.last()
        out.add(Slot(cur.key, cur.boss, 0, 0, cur.label, KIND_CENTER))
        val prev = ring.dropLast(1).reversed()          // k = 1 (가장 최근) ...
        val p = prev.size
        val fixed = ArrayList<Pair<Item, Int>>()
        if (r80 != null) fixed.add(r80 to KIND_80)
        if (special != null) fixed.add(special to KIND_SPECIAL)
        val f = fixed.size
        // 아래쪽 칸 수 = (지난 보스 + 고정 칸) / 2 — 홀수면 위가 하나 더
        val lowerWanted = (p + f) / 2
        val ringLowerWanted = if (p < WRAP_FROM_PREV) 0 else max(0, lowerWanted - f)
        var upper = p - ringLowerWanted
        if (upper > side) upper = side
        val ringLower = min(p - upper, max(0, side - f))
        // 위
        for (k in 1..upper) {
            val it = prev[k - 1]
            out.add(Slot(it.key, it.boss, -1, k, it.label, KIND_RING))
        }
        // 아래: 고정 칸 먼저
        var pos = 0
        for ((it, kind) in fixed) {
            pos++
            if (pos > side) break
            out.add(Slot(it.key, it.boss, 1, pos, it.label, kind))
        }
        // 아래로 돌아온 보스: 가장 오래된 것(k 큰 것)이 고정 칸 바로 아래
        for (j in 0 until ringLower) {
            val k = upper + ringLower - j          // 큰 k 부터
            val it = prev[k - 1]
            out.add(Slot(it.key, it.boss, 1, f + 1 + j, it.label, KIND_RING))
        }
        return out
    }
}
