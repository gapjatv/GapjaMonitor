package tv.gapja.monitor.core

/**
 * 80라운드 침공특수보스 확정 + 조건별 안내 멘트
 *
 * ⚠️ 여기는 '예측'이 아니라 '확정(소거법)'이다.
 *    침공특수보스 3종은 30·50·80라운드에 중복 없이 1종씩 배정되므로,
 *    2종이 인식되면 남은 1종은 논리적으로 80R이 된다. 통계가 0판이어도 정확도 100%.
 */
object Predictor {

    /** 80R 확정 멘트 (조건 보스가 인식되지 않았을 때) */
    val TTS_80R: Map<String, String> = mapOf(
        "거대 전기로봇" to "80라운드 거대 전기로봇 입니다. 물리딜러 준비",
        "악마 모노폴리" to "80라운드 악마 모노폴리 입니다. 마법딜러 준비",
        "쌍둥이 슬라임" to "80라운드 쌍둥이 슬라임 입니다. 마법,또는 물리 결정하세요"
    )

    /**
     * 조건 판정 대상 — 80R 보스별로 '어떤 일반 침공보스의 인식 여부를 보는지'.
     * 적힌 순서가 조건 키를 만들 때의 연결 순서가 된다.
     */
    val COND_WATCH: Map<String, List<String>> = mapOf(
        "거대 전기로봇" to listOf("그런트"),
        "악마 모노폴리" to listOf("양술사"),
        "쌍둥이 슬라임" to listOf("양술사", "그런트")
    )

    /**
     * 조건별 멘트. 키 형식은 "{80R보스}|{인식된 보스들을 + 로 연결}".
     * 이미 잡은 보스는 80R 후보에서 '빠짐'을 알려주기 위한 것이다.
     */
    val TTS_80R_COND: Map<String, String> = mapOf(
        "거대 전기로봇|그런트" to "80라운드 전기로봇 입니다. 물리준비 그런트 빠짐",
        "악마 모노폴리|양술사" to "80라운드 악마 모노폴리 입니다. 마법딜러 준비, 양술사 빠짐",
        "쌍둥이 슬라임|양술사" to "80라운드 쌍둥이 슬라임. 양술사 빠짐",
        "쌍둥이 슬라임|그런트" to "80라운드 쌍둥이 슬라임. 그런트 빠짐",
        "쌍둥이 슬라임|양술사+그런트" to "80라운드 쌍둥이 슬라임 양술, 그런트 둘다 빠짐"
    )

    /** 설정 화면에 표시할 조건 설명 */
    val COND_LABEL: Map<String, String> = mapOf(
        "거대 전기로봇|그런트" to "그런트 인식됨",
        "악마 모노폴리|양술사" to "양술사 인식됨",
        "쌍둥이 슬라임|양술사" to "양술사만 인식됨",
        "쌍둥이 슬라임|그런트" to "그런트만 인식됨",
        "쌍둥이 슬라임|양술사+그런트" to "양술사 + 그런트 둘 다"
    )

    /** 침공특수보스 3종이 나올 수 있는 순서 6가지 */
    fun allSpecialPerms(): List<String> {
        val a = BossCatalog.INVASION_SPECIAL
        val out = ArrayList<String>(6)
        for (i in a.indices) for (j in a.indices) for (k in a.indices) {
            if (i != j && j != k && i != k) out.add("${a[i]}>${a[j]}>${a[k]}")
        }
        return out
    }

    /**
     * 아직 인식되지 않은 침공특수보스가 1종만 남았으면 그것을 돌려준다.
     * 2종 이상 남았으면 null — 아직 확정할 수 없다.
     */
    fun deduce80R(seen: Set<String>): String? {
        val remaining = BossCatalog.INVASION_SPECIAL.filter { it !in seen }
        return if (remaining.size == 1) remaining[0] else null
    }

    /**
     * 확정 시점의 '조건 키'를 만든다.
     *
     *   거대 전기로봇 + 그런트 인식          → "거대 전기로봇|그런트"
     *   쌍둥이 슬라임 + 양술사·그런트 둘 다   → "쌍둥이 슬라임|양술사+그런트"
     *   조건 보스가 하나도 인식되지 않음      → null (기존 멘트 사용)
     */
    fun condKey(boss: String, recognized: Set<String>): String? {
        val watch = COND_WATCH[boss] ?: return null
        val hit = watch.filter { it in recognized }
        if (hit.isEmpty()) return null
        return "$boss|${hit.joinToString("+")}"
    }

    /**
     * 80R 확정 안내로 읽어줄 문구를 결정한다.
     *
     * [우선순위]
     *   ① 사용자가 바꾼 조건별 멘트
     *   ② 기본 조건별 멘트
     *   ③ 사용자가 바꾼 기존 멘트
     *   ④ 기본 확정 멘트
     *
     * @param condKey 확정된 그 순간에 붙잡아 둔 조건 키.
     *                [CondKey.AUTO] 를 넘기면 recognized 로 즉석 판정한다.
     *                null 을 넘기면 '조건 없음(기존 멘트)'으로 확정 처리한다.
     *                → 확정 순간의 상태를 3초 뒤까지 그대로 쓰기 위한 구분이다.
     * @return (문구, 실제로 쓰인 조건 키 또는 null)
     */
    fun message(
        boss: String,
        recognized: Set<String>,
        condKey: String? = CondKey.AUTO,
        userCond: Map<String, String> = emptyMap(),
        userBase: Map<String, String> = emptyMap()
    ): Pair<String?, String?> {
        val key = if (condKey == CondKey.AUTO) condKey(boss, recognized) else condKey
        if (key != null) {
            val m = userCond[key]?.takeIf { it.isNotBlank() }
                ?: TTS_80R_COND[key]?.takeIf { it.isNotBlank() }
            if (m != null) return m.trim() to key
        }
        val base = userBase[boss]?.takeIf { it.isNotBlank() }
            ?: TTS_80R[boss]?.takeIf { it.isNotBlank() }
        return base?.trim() to null
    }

    /**
     * 이번 판에서 아직 나오지 않은 침공 메인보스 후보.
     * 태초 전용 보스와 이미 나온 보스는 제외한다.
     */
    fun remainingMainCandidates(activated: Collection<String>): List<String> =
        BossCatalog.INVASION_MAIN_POOL.filter { it !in activated }

    /**
     * 남은 침공 메인보스 후보가 이 마릿수가 되면(= 70R 보스가 나온 직후) 80R 예상 보스를 알려준다.
     * PC판 미출현 팝업 기준과 같다. (후보 11종 − 이미 나온 7종 = 4종)
     */
    const val REMAIN_ANNOUNCE_COUNT = 4

    /**
     * 남은 후보를 알려야 하는 순간이면 그 후보들을, 아니면 null.
     * 침공에서만 알려 준다 (태초는 후보 구조가 달라서 PC판도 자동 안내를 하지 않는다).
     */
    fun remainingToAnnounce(activated: Collection<String>, mode: GameMode): List<String>? {
        if (mode != GameMode.INVASION) return null
        val rem = remainingMainCandidates(activated)
        return if (rem.size == REMAIN_ANNOUNCE_COUNT) rem else null
    }

    /**
     * 태초 80R 보스 확정 (v4.1) — 태초 전용 보스 3종(나하투·반파이어·블랑카) 중 2종이 인식됐으면 남은 1종.
     *
     * 30R · 60R · 80R 에 3종이 돌아가며 나오므로, 두 번째 보스(= 60R)가 나온 직후 마지막 1종이 80R 이다.
     * 메인보스를 이미 8마리 이상 인식했다면 두 번째 보스가 80R 자신일 수 있어 알리지 않는다.
     *
     * @param activated 인식된 순서
     * @param mainCount 지금까지 인식한 메인보스 마릿수
     * @return 80R 로 확정된 보스 (아직 아니면 null)
     */
    fun normal80R(activated: Collection<String>, mainCount: Int): String? {
        val seen = BossCatalog.NORMAL_ROUND_BOSSES.filter { it in activated }
        if (seen.size != 2) return null
        if (mainCount >= 8) return null
        return BossCatalog.NORMAL_ROUND_BOSSES.firstOrNull { it !in seen }
    }

    /** 이름 끝 글자에 받침이 있으면 "이", 없으면 "가" (한글이 아니면 "이") */
    fun iga(name: String): String {
        val c = name.trim().lastOrNull() ?: return "이"
        if (c !in '\uAC00'..'\uD7A3') return "이"
        return if ((c - '\uAC00') % 28 != 0) "이" else "가"
    }

    /** 예) "80라운드 예상보스는 그런트, 샤먼, 매지션, 사신이 남아 있습니다" */
    fun remainingSpeech(names: List<String>): String =
        "80라운드 예상보스는 ${names.joinToString(", ")}${iga(names.lastOrNull() ?: "")} 남아 있습니다"

    // ── 남은 보스 확률 (v3.8) — PC판 calc_remaining_boss_probs / build_remaining_boss_briefing 과 같은 기준 ──

    /** 남은 후보 한 마리의 상대 확률 (남은 후보끼리 합이 100%) */
    data class BossChance(val name: String, val pct: Double)

    /**
     * 남은 후보 확률 계산 결과.
     * @param list 확률 높은 순 (같으면 이름순)
     * @param basis 어떤 기록으로 계산했는지 설명
     * @param hasData 누적 기록으로 계산했으면 true, 기록이 없어 똑같이 나눴으면 false
     */
    data class ChanceResult(val list: List<BossChance>, val basis: String, val hasData: Boolean)

    const val BASIS_SLOT = "라운드별 기록"
    const val BASIS_STATS = "합산 통계(PC·폰·뮤뮤)의 라운드별 기록"
    const val BASIS_OVERALL = "전체 등장 확률"
    const val BASIS_NONE = "기록 없음(똑같이 나눔)"

    /**
     * 남은 후보들끼리의 '상대 출현 확률'을 누적 기록(과거 판들)으로 계산한다.
     * 합이 100% 가 되게 정규화하므로 "남은 것들 중에 누가 제일 유력한가"를 바로 알 수 있다.
     *
     * [기준 우선순위] — PC판과 같다
     *   ① 라운드별 기록: 같은 자리(slot 번째 메인보스 = slot×10 라운드)에 그 보스가 몇 번 나왔나  ← 가장 정확
     *   ② 전체 등장 확률: ①이 전부 0이면, 그 보스가 나올 기회가 있었던 판 중 몇 번 나왔나
     *   ③ 똑같이 나눔: 기록이 아예 없을 때
     *
     * @param cands 남은 후보
     * @param games 누적 기록(침공 판들)
     * @param slot 다음에 나올 메인보스 순번 (70R 보스가 나온 직후면 8 = 80라운드)
     * @param stats (v4.2) PC·폰·뮤뮤가 쌓은 숫자를 합친 침공 통계 — 있고 이 자리의 기록이 있으면 ①을 이 통계로 계산한다.
     *              (앱이 직접 쌓은 판도 이 통계에 이미 들어 있다. 없으면 games 로 계산한다)
     */
    fun remainingChances(
        cands: List<String>, games: List<GameRecord>, slot: Int, stats: ModeBlock? = null
    ): ChanceResult {
        if (cands.isEmpty()) return ChanceResult(emptyList(), "후보 없음", false)
        val idx = slot - 1

        // ① 라운드별 기록 — 합산 통계가 있으면 그것으로
        if (stats != null && idx >= 0) {
            val w = HashMap<String, Double>()
            for (n in cands) w[n] = stats.slotCount(n, slot).toDouble()
            if (w.values.sum() > 0.0) return normalized(cands, w, BASIS_STATS, true)
        }
        val bySlot = HashMap<String, Double>()
        for (n in cands) {
            bySlot[n] = if (idx < 0) 0.0
            else games.count { it.main.size > idx && it.main[idx] == n }.toDouble()
        }
        if (bySlot.values.sum() > 0.0) return normalized(cands, bySlot, BASIS_SLOT, true)

        // ② 전체 등장 확률 — 그 보스의 평균 등장 순번까지 진행된 판만 분모로 쓴다 (짧게 끝난 판은 빠짐)
        val overall = HashMap<String, Double>()
        for (n in cands) {
            val slots = ArrayList<Int>()
            for (g in games) {
                val i = g.main.indexOf(n)
                if (i >= 0) slots.add(i + 1)
            }
            if (slots.isEmpty()) { overall[n] = 0.0; continue }
            val avg = Math.round(slots.sum().toDouble() / slots.size).toInt().coerceAtLeast(1)
            val denom = games.count { it.main.size >= avg }.coerceAtLeast(slots.size)
            overall[n] = minOf(100.0, slots.size * 100.0 / denom)
        }
        if (overall.values.sum() > 0.0) return normalized(cands, overall, BASIS_OVERALL, true)

        // ③ 기록이 없으면 똑같이 나눈다
        val even = 100.0 / cands.size
        return ChanceResult(
            cands.map { BossChance(it, even) }.sortedBy { it.name }, BASIS_NONE, false
        )
    }

    private fun normalized(
        cands: List<String>, w: Map<String, Double>, basis: String, hasData: Boolean
    ): ChanceResult {
        val total = cands.sumOf { w[it] ?: 0.0 }
        val list = cands
            .map { BossChance(it, (w[it] ?: 0.0) / total * 100.0) }
            .sortedWith(compareBy({ -it.pct }, { it.name }))
        return ChanceResult(list, basis, hasData)
    }

    /** 확률 글자 — 소수 첫째 자리까지, 끝이 .0 이면 정수로 (예: 60 / 33.3) */
    fun pctText(pct: Double): String =
        String.format(java.util.Locale.US, "%.1f", pct).trimEnd('0').trimEnd('.')

    /**
     * 남은 후보 + 가장 높은 보스를 한 문장으로 만든다.
     *   예) "80라운드 예상보스는 양술사, 사신, 닥터, 샤먼이 남아 있습니다. 양술사 60퍼센트로 가장 높습니다"
     * 이름은 확률 높은 순으로 차례대로 읽는다.
     * 기록이 없어 똑같이 나눈 경우에는 '가장 높은' 보스를 말하지 않는다 (의미가 없으므로 이름만 읽는다).
     * 1등이 공동이면 공동 1등을 모두 말한다.
     */
    fun remainingSpeechWithChances(r: ChanceResult): String {
        val names = r.list.map { it.name }
        if (names.isEmpty()) return ""
        val head = remainingSpeech(names)
        if (!r.hasData) return head
        val top = r.list.first()
        val tops = r.list.filter { top.pct - it.pct < 0.05 }
        val tail = if (tops.size == 1)
            "${top.name} ${pctText(top.pct)}퍼센트로 가장 높습니다"
        else
            "${tops.joinToString(", ") { it.name }} 각각 ${pctText(top.pct)}퍼센트로 가장 높습니다"
        return "$head. $tail"
    }

    /** 로그용 한 줄 — 예) "1위 양술사(60.0%) / 2위 사신(25.0%) …  [기준: 라운드별 기록]" */
    fun chanceLog(r: ChanceResult): String =
        r.list.mapIndexed { i, c -> "${i + 1}위 ${c.name}(${String.format(java.util.Locale.US, "%.1f", c.pct)}%)" }.joinToString(" / ") +
                "  [기준: ${r.basis}]"

    /**
     * 일반 침공 보스 마릿수 — 침공특수보스는 세지 않는다.
     * PC판의 `len([b for b in order if b not in INVASION_HIDDEN_BOSSES])` 와 같다.
     */
    fun mainCount(activated: Collection<String>, mode: GameMode = GameMode.INVASION): Int =
        activated.count { !BossCatalog.isUncounted(it, mode) }
}

/** [Predictor.message] 의 condKey 기본값 표식 */
object CondKey {
    /**
     * '아직 판정하지 않았음'을 뜻한다.
     *
     * null 은 '조건 보스가 하나도 인식되지 않았음(= 기존 멘트)'이라는 확정된 결과이므로
     * 반드시 구분해야 한다. 섞으면, 확정 순간엔 그런트가 없었는데 3초 사이에
     * 인식되어 멘트가 바뀌는 문제가 생긴다.
     */
    const val AUTO = "__auto__"
}
