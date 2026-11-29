package tv.gapja.monitor.core

/**
 * PC판 boss_mode_stats.json 중 '침공' 모드 누적 통계 (읽기 전용) (v4.0)
 *
 * PC판은 판이 끝날 때마다 아래 숫자를 계속 더해 쌓는다.
 *   • slot_hist      : {보스: {메인슬롯번호: 등장횟수}}  ← "몇 라운드에 이 보스가 몇 번 나왔나"
 *   • main_depth_hist: {메인보스 진행 수: 판수}         ← "몇 마리까지 간 판이 몇 번이었나"
 *   • pred80         : 80라운드 예측 맞힘/틀림
 * 앱은 이 숫자를 그대로 읽어 '남은 보스 확률' 계산의 바탕으로 쓴다.
 */
class PcModeStats(
    /** 침공 총 판수 */
    val games: Int,
    /** 보스 → (메인슬롯번호 → 등장횟수) */
    val slotHist: Map<String, Map<Int, Int>>,
    /** 메인보스 진행 수 → 판수 */
    val mainDepthHist: Map<Int, Int>,
    val pred80Hit: Int,
    val pred80Miss: Int
) {
    /** 이 보스가 slot 번째 메인보스 자리(= slot×10 라운드)에 나온 횟수 */
    fun slotCount(boss: String, slot: Int): Int = slotHist[boss]?.get(slot) ?: 0

    /** 메인보스 slot 마리 이상 진행된 판 수 (예: 8 → 80라운드까지 간 판) */
    fun reachedSlot(slot: Int): Int =
        mainDepthHist.entries.filter { it.key >= slot }.sumOf { it.value }
}
