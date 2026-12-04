package tv.gapja.monitor.core

/**
 * 가로 화면 속 '세로 게임 화면' 찾기 (v5.0)
 *
 * 뮤뮤플레이어를 가로로 켜 두면(멀티 인스턴스 등) 세로 게임이 화면 가운데에 좁게 나오고
 * 양옆이 검은 띠가 되는 경우가 있다. 이때 세로 화면 기준으로 정해 둔 기본 인식위치를
 * 그 좁은 게임 화면 안에 맞춰 쓰기 위해, 검은 띠가 아닌 가로 범위를 찾는다.
 *
 * Android·OpenCV 에 기대지 않는 순수 계산이다 (그래서 로컬 테스트가 쉽다).
 */
object GameArea {

    /** 밝은 칸이 이 비율 이상인 열을 '게임이 있는 열'로 본다 (검은 띠 위에 얹힌 작은 오버레이는 무시) */
    const val COL_BRIGHT_MIN = 0.15

    /** 게임이 있는 열이 이만큼은 이어져야 게임 화면 후보로 인정한다 */
    const val RUN_MIN = 5

    /** 열 사이가 이 칸 수 이하로 비어 있으면 같은 덩어리로 본다 (게임 속 어두운 줄무늬 · 오버레이 사이 틈 처리) */
    const val GAP_MAX = 24

    /** 양옆 검은 띠를 합쳐 화면 너비의 이 비율 이상이어야 '세로 게임 + 검은 띠'로 본다 */
    const val BARS_MIN = 0.12

    /** 게임 영역의 가로÷세로 가 이 범위 안이어야 세로 게임으로 본다 (9:16 = 0.5625, 9:20 = 0.45) */
    const val ASPECT_MIN = 0.30
    const val ASPECT_MAX = 0.80

    /** 게임 영역 안 열 중 이 비율 이상이 '게임이 있는 열'이어야 한다 */
    const val FILL_MIN = 0.90

    /**
     * @param colBright 열마다 '어둡지 않은 칸의 비율(0~1)'
     * @param height    화면 높이(픽셀) — 가로÷세로 비율 계산용
     * @return [시작 열, 끝 열(포함 안 함)] — 세로 게임 화면을 못 찾으면 null
     */
    fun findPortrait(colBright: DoubleArray, height: Int): IntArray? {
        val w = colBright.size
        if (w < 40 || height <= 0 || w <= height) return null
        val on = BooleanArray(w) { colBright[it] >= COL_BRIGHT_MIN }

        // 게임이 있는 열이 이어진 덩어리 중 가장 넓은 것 = 게임 화면
        // (검은 띠 위에 따로 떨어져 얹힌 작은 오버레이는 더 좁은 덩어리라 무시된다)
        var bestS = -1
        var bestE = -1
        var s = -1
        var lastOn = -1
        for (i in 0 until w) {
            if (on[i]) {
                if (s < 0) s = i
                lastOn = i
            } else if (s >= 0 && i - lastOn > GAP_MAX) {
                if (lastOn - s > bestE - bestS) { bestS = s; bestE = lastOn }
                s = -1
            }
        }
        if (s >= 0 && lastOn - s > bestE - bestS) { bestS = s; bestE = lastOn }
        if (bestS < 0 || bestE - bestS + 1 < RUN_MIN) return null
        val first = bestS
        val last = bestE

        val aw = last - first + 1
        val bars = w - aw
        if (bars < w * BARS_MIN) return null
        val aspect = aw.toDouble() / height
        if (aspect < ASPECT_MIN || aspect > ASPECT_MAX) return null

        var filled = 0
        for (i in first..last) if (on[i]) filled++
        if (filled < aw * FILL_MIN) return null

        return intArrayOf(first, last + 1)
    }

    /**
     * 세로 화면 기준 비율 네모([왼, 위, 오른, 아래])를 게임 영역([areaL, areaR] = 화면 너비 대비 0~1)
     * 안으로 옮긴다. 세로(위·아래)는 그대로다.
     */
    fun mapRect(portrait: FloatArray, areaL: Float, areaR: Float): FloatArray {
        val aw = areaR - areaL
        return floatArrayOf(
            areaL + portrait[0] * aw,
            portrait[1],
            areaL + portrait[2] * aw,
            portrait[3]
        )
    }
}
