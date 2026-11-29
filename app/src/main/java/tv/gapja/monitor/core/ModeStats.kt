package tv.gapja.monitor.core

import kotlin.math.max

/**
 * 한 모드(태초 또는 침공)의 누적 통계 (v4.2) — PC판 boss_mode_stats.json 의 한 칸과 같은 구조.
 *
 * PC판은 판이 끝날 때마다 아래 숫자를 계속 더해 쌓는다.
 *   • games          : 총 판수
 *   • depthHist      : {진행 깊이(보스 수): 판수}
 *   • bosses         : {보스: 등장횟수}
 *   • slots          : {보스: [등장 순번 합, 표본 수]}
 *   • mainDepthHist  : {메인보스 진행 수: 판수}
 *   • slotHist       : {보스: {메인슬롯번호: 등장횟수}}  ← "몇 라운드에 이 보스가 몇 번 나왔나"
 *   • pred80         : 80라운드 예측 맞힘/틀림 (PC판만 쌓는다)
 * 폰·뮤뮤·PC 가 각자 '자기가 쌓은 숫자'만 올리고, 서로의 숫자를 더해서 쓴다.
 */
class ModeBlock {
    var games = 0
    val depthHist = HashMap<Int, Int>()
    val bosses = HashMap<String, Int>()
    val slots = HashMap<String, IntArray>()
    val mainDepthHist = HashMap<Int, Int>()
    val slotHist = HashMap<String, HashMap<Int, Int>>()
    var pred80Hit = 0
    var pred80Miss = 0

    /** 이 보스가 slot 번째 메인보스 자리(= slot×10 라운드)에 나온 횟수 */
    fun slotCount(boss: String, slot: Int): Int = slotHist[boss]?.get(slot) ?: 0

    /** 메인보스 slot 마리 이상 진행된 판 수 (예: 8 → 80라운드까지 간 판) */
    fun reachedSlot(slot: Int): Int =
        mainDepthHist.entries.filter { it.key >= slot }.sumOf { it.value }

    fun isEmpty(): Boolean = games == 0 && bosses.isEmpty() && slotHist.isEmpty()

    /**
     * 보스 등장 한 번을 더한다 (PC판 record_boss_appearance). sign = -1 이면 되돌린다.
     * @param slot 이번 판에서 몇 번째로 등장했는지 (평균 등장 순번용)
     * @param mainSlot 침공특수보스를 뺀 메인보스 순번 (null 이면 기록 안 함)
     */
    fun addAppearance(name: String, slot: Int?, mainSlot: Int?, sign: Int = 1) {
        bosses[name] = max(0, (bosses[name] ?: 0) + sign)
        if (slot != null && slot > 0) {
            val cur = slots.getOrPut(name) { IntArray(2) }
            cur[0] = max(0, cur[0] + sign * slot)
            cur[1] = max(0, cur[1] + sign)
        }
        if (mainSlot != null && mainSlot > 0) {
            val h = slotHist.getOrPut(name) { HashMap() }
            val v = max(0, (h[mainSlot] ?: 0) + sign)
            if (v == 0) h.remove(mainSlot) else h[mainSlot] = v
            if (h.isEmpty()) slotHist.remove(name)
        }
    }

    /** 한 판이 끝났을 때 (PC판 record_game_played) */
    fun addGame(depth: Int, mainDepth: Int?) {
        games += 1
        depthHist[depth] = (depthHist[depth] ?: 0) + 1
        if (mainDepth != null) mainDepthHist[mainDepth] = (mainDepthHist[mainDepth] ?: 0) + 1
    }

    /** 다른 쪽 숫자를 그대로 더한다 */
    fun mergeFrom(o: ModeBlock) {
        games += o.games
        for ((k, v) in o.depthHist) depthHist[k] = (depthHist[k] ?: 0) + v
        for ((k, v) in o.bosses) bosses[k] = (bosses[k] ?: 0) + v
        for ((k, v) in o.slots) {
            val cur = slots.getOrPut(k) { IntArray(2) }
            cur[0] += v[0]; cur[1] += v[1]
        }
        for ((k, v) in o.mainDepthHist) mainDepthHist[k] = (mainDepthHist[k] ?: 0) + v
        for ((boss, h) in o.slotHist) {
            val mine = slotHist.getOrPut(boss) { HashMap() }
            for ((s, c) in h) mine[s] = (mine[s] ?: 0) + c
        }
        pred80Hit += o.pred80Hit
        pred80Miss += o.pred80Miss
    }
}

/** 태초 + 침공 통계 */
class ModeStats {
    val normal = ModeBlock()
    val invasion = ModeBlock()

    fun block(invasionMode: Boolean): ModeBlock = if (invasionMode) invasion else normal

    fun isEmpty(): Boolean = normal.isEmpty() && invasion.isEmpty()

    fun mergeFrom(o: ModeStats) {
        normal.mergeFrom(o.normal)
        invasion.mergeFrom(o.invasion)
    }
}
