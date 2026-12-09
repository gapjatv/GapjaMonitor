package tv.gapja.monitor.core

/**
 * 능력치 알림 (v5.3) — 방깍 · 공증 · 공속 · 마법회복.
 *
 * 게임 화면 아래쪽 능력치 줄(아이콘 + 숫자)을 읽어서, 숫자가 정해 둔 구간에 들어가면 그 구간 소리를 한 번 읽는다.
 * 안드로이드·OpenCV 를 쓰지 않는 순수 로직만 여기에 둔다 (읽는 것은 StatReader, 소리는 Speaker).
 *
 *   구간 = 이 숫자 '이상'. 예) 마법회복 구간 250 · 300 이 있으면 250 이상 ~ 300 미만은 '마법회복250'.
 *   알림 = 구간이 위로 바뀌었을 때, 그 구간이 체크돼 있으면 한 번. 떨어졌다가 다시 올라와도 또 알린다 (같은 구간 5초 안 반복만 막음)
 *   공증 터짐 = 공증이 정해 둔 만큼(기본 250) 이상 한 번에 떨어지면 (마마 캐릭터가 죽은 것) 따로 알린다.
 */
object StatTiers {

    /**
     * 능력치 하나 — key: 저장용 이름, label: 화면·소리 파일 이름 (공증500.mp3), pct: 숫자 뒤에 % 가 붙는지,
     * goal: 목표 (이 숫자 이상이면 게임 위 능력치 창에서 금색, v5.5 — 설정에서 바꿀 수 있다)
     */
    data class Stat(val key: String, val label: String, val fullName: String, val pct: Boolean,
                    val defaults: List<Int>, val goal: Int)

    val BANG = Stat("bang", "방깍", "방어력 감소", false,
        listOf(150, 250, 350, 450, 550, 650, 750, 850, 950, 1000, 1200), goal = 700)
    val ATK = Stat("atk", "공증", "공격력", true,
        listOf(500, 600, 700, 800, 900, 1000, 1100, 1200, 1300, 1400, 1500, 1600, 1700, 1800, 1900,
            2000, 2100, 2200, 2300, 2400, 2500), goal = 1200)
    val ASPD = Stat("aspd", "공속", "공격속도", true,
        listOf(30, 40, 50, 60, 70, 80, 90, 100, 110, 120, 130, 140, 150, 160, 170, 180, 190,
            200, 210, 220, 230, 240, 250, 260, 270, 280, 290, 300), goal = 120)
    val MANA = Stat("mana", "마법회복", "마법 회복", true,
        listOf(250, 300, 350, 400, 500, 600, 700, 800, 900, 1000), goal = 550)

    /** 화면 순서 (게임에서 보이는 순서와 같게) */
    val ALL = listOf(BANG, ATK, ASPD, MANA)

    fun byKey(key: String): Stat? = ALL.firstOrNull { it.key == key }

    /** 공증 터짐 기본값 — 공증이 한 번에 이만큼(%) 이상 떨어지면 알린다 */
    const val CRASH_DEFAULT = 250

    /**
     * 같은 구간을 다시 읽지 않는 시간 — v5.4: 30초 → 5초.
     * 떨어졌다가(공증 터짐 등) 다시 올라오면 그 구간을 또 알려 준다. 경계에서 숫자가 깜빡일 때만 5초 동안 막는다.
     */
    const val REPEAT_GAP_MS = 5_000L

    /** 공증 터짐을 다시 알리지 않는 시간 */
    const val CRASH_GAP_MS = 5_000L

    /** 이 숫자가 들어가는 구간 (구간 숫자 이하 중 가장 큰 것) — 가장 낮은 구간보다 작으면 null */
    fun bracket(tiers: List<Int>, value: Int): Int? {
        var best: Int? = null
        for (t in tiers) if (t <= value && (best == null || t > best)) best = t
        return best
    }

    /** 읽은 글자("1279%", "172") 를 숫자로. 모양이 틀리면 null */
    fun parse(stat: Stat, text: String?): Int? {
        if (text.isNullOrEmpty()) return null
        val digits: String
        if (stat.pct) {
            if (!text.endsWith("%")) return null
            digits = text.dropLast(1)
        } else {
            if (text.contains('%')) return null
            digits = text
        }
        if (digits.isEmpty() || digits.length > 5 || !digits.all { it in '0'..'9' }) return null
        return digits.toIntOrNull()
    }

    /** 목표에 닿았는지 (goal 0 이하 = 목표 안 씀) */
    fun reachedGoal(value: Int?, goal: Int): Boolean = value != null && goal > 0 && value >= goal

    /** 80R 도착 능력치를 서버로 보낼 글자 — "bang:800,atk:1200,aspd:120,mana:550" (모르는 값은 뺌) */
    fun s80Param(values: Map<String, Int>): String =
        ALL.mapNotNull { st -> values[st.key]?.let { "${st.key}:$it" } }.joinToString(",")

    /** 80R 도착 능력치 글자 — "방깍 800 · 공증 1200% · 공속 120% · 마법회복 550%" (모르는 값은 -) */
    fun arrivalText(values: Map<String, Int>): String =
        ALL.joinToString(" · ") { st ->
            val v = values[st.key]
            "${st.label} ${if (v == null) "-" else "$v${if (st.pct) "%" else ""}"}"
        }

    /** "150,250,350" ↔ 숫자 목록 */
    fun parseList(s: String?): List<Int> =
        s?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.filter { it > 0 }?.distinct()?.sorted() ?: emptyList()

    fun joinList(l: Collection<Int>): String = l.distinct().sorted().joinToString(",")
}

/**
 * 능력치 하나를 따라가며 언제 알릴지 정한다.
 *
 *   • 같은 숫자를 2번 연속 읽어야 확정한다 (숫자가 바뀔 때 크게 튀어나오는 순간·빨간 숫자 순간을 거른다)
 *   • 못 읽으면(룰렛에 가려짐 · 아이콘 없음) 이전 값을 그대로 둔다. 다시 보였을 때 바뀌었으면 그때 알린다
 */
class StatTracker {

    /** 확정된 지금 값 (아직 없으면 null) */
    var value: Int? = null
        private set

    /** 지금 들어 있는 구간 */
    var bracket: Int? = null
        private set

    private var cand: Int? = null
    private var candN = 0
    private val lastSaid = HashMap<Int, Long>()
    private var lastCrashAt: Long? = null

    /**
     * @param changed 확정 값이 바뀌었는지 (화면을 다시 그린다)
     * @param sayTier 읽어 줄 구간 (없으면 null)
     * @param crashDrop 공증 터짐으로 알릴 떨어진 양 (없으면 null)
     */
    data class Result(val changed: Boolean, val sayTier: Int?, val crashDrop: Int?)

    /**
     * 한 번 읽은 결과를 넣는다.
     * @param read 읽은 숫자 (못 읽었으면 null → 이전 값 유지)
     * @param tiers 이 능력치의 구간 목록
     * @param checked 그 구간을 읽어 줄지 (체크했는지)
     * @param downAlso 내려갈 때도 읽을지
     * @param crashDrop 이만큼 이상 한 번에 떨어지면 터짐으로 알린다 (0 이하 = 안 씀)
     */
    fun feed(
        read: Int?, now: Long, tiers: List<Int>, checked: (Int) -> Boolean,
        downAlso: Boolean = false, crashDrop: Int = 0, confirmReads: Int = 2
    ): Result {
        if (read == null) return NOTHING
        if (read == cand) candN++ else { cand = read; candN = 1 }
        if (candN < confirmReads || read == value) return NOTHING
        val old = value
        value = read

        var crash: Int? = null
        if (crashDrop > 0 && old != null && old - read >= crashDrop &&
            (lastCrashAt.let { it == null || now - it >= StatTiers.CRASH_GAP_MS })) {
            crash = old - read
            lastCrashAt = now
        }

        var say: Int? = null
        val b = StatTiers.bracket(tiers, read)
        val ob = bracket
        bracket = b
        if (b != null && b != ob) {
            val up = ob == null || b > ob
            if ((up || downAlso) && checked(b)) {
                val last = lastSaid[b]
                if (last == null || now - last >= StatTiers.REPEAT_GAP_MS) {
                    say = b
                    lastSaid[b] = now
                }
            }
        }
        return Result(true, say, crash)
    }

    /** 판이 끝났을 때 (로비) — 처음부터 다시 */
    fun reset() {
        value = null; bracket = null; cand = null; candN = 0
        lastSaid.clear(); lastCrashAt = null
    }

    companion object {
        private val NOTHING = Result(false, null, null)
    }
}
