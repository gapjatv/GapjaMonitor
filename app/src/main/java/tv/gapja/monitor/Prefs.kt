package tv.gapja.monitor

import android.content.Context
import tv.gapja.monitor.core.GameMode
import tv.gapja.monitor.core.BossCatalog
import tv.gapja.monitor.core.Predictor
import tv.gapja.monitor.core.StatTiers

/**
 * 설정값 저장소 (SharedPreferences).
 *
 * PC판 설정(2)에 있던 값들을 폰에서도 조절할 수 있게 한 것이다.
 * 기본값은 모두 PC판과 같다.
 */
object Prefs {

    private const val F = "gapja"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(F, Context.MODE_PRIVATE)

    /** 설정 전체 (설정 백업·되살리기용) */
    fun raw(ctx: Context): android.content.SharedPreferences = sp(ctx)

    // ── 보스별 멘트 (v4.6) ───────────────────────────────────
    /** 보스가 나왔을 때 읽을 내 멘트 (비어 있으면 기본) */
    fun bossPhrase(ctx: Context, boss: String): String = sp(ctx).getString("phrase_$boss", "") ?: ""
    fun setBossPhrase(ctx: Context, boss: String, v: String) {
        val e = sp(ctx).edit()
        if (v.isBlank()) e.remove("phrase_$boss") else e.putString("phrase_$boss", v.trim())
        e.apply()
    }

    /** 태초 80R 보스 예고 때 읽을 내 멘트 (비어 있으면 기본) */
    fun bossPhrase80(ctx: Context, boss: String): String = sp(ctx).getString("phrase80_$boss", "") ?: ""
    fun setBossPhrase80(ctx: Context, boss: String, v: String) {
        val e = sp(ctx).edit()
        if (v.isBlank()) e.remove("phrase80_$boss") else e.putString("phrase80_$boss", v.trim())
        e.apply()
    }

    /** 태초 80R 기본 멘트 — 나하투만 대비 멘트 */
    fun default80Phrase(boss: String): String =
        if (boss == "나하투") "80라운드 나하투 로카 또는 우치 준비하세요" else "80라운드 보스 ${boss}입니다"

    /** 태초 80R 에 실제로 읽을 멘트 */
    fun phrase80(ctx: Context, boss: String): String = bossPhrase80(ctx, boss).ifBlank { default80Phrase(boss) }

    // ── 감시 ──────────────────────────────────────────────────────

    /** 화면 축소 비율 — 작을수록 빠르고, 너무 작으면 작은 보스를 놓친다 */
    fun downscale(ctx: Context): Double =
        sp(ctx).getInt("downscale", 50).coerceIn(25, 100) / 100.0

    fun setDownscale(ctx: Context, pct: Int) =
        sp(ctx).edit().putInt("downscale", pct.coerceIn(25, 100)).apply()

    /** 한 바퀴 돌고 쉬는 시간(ms) */
    fun intervalMs(ctx: Context): Long =
        sp(ctx).getInt("interval", 150).coerceIn(50, 2000).toLong()

    fun setIntervalMs(ctx: Context, ms: Int) =
        sp(ctx).edit().putInt("interval", ms.coerceIn(50, 2000)).apply()

    /** 마지막으로 쓴 모드 */
    fun mode(ctx: Context): String = sp(ctx).getString("mode", "invasion") ?: "invasion"

    fun setMode(ctx: Context, key: String) = sp(ctx).edit().putString("mode", key).apply()

    // ── 타일 구제 ─────────────────────────────────────────────────

    /** 같은 원점에 동의해야 하는 최소 조각 수 (0이면 타일구제 끔) */
    fun tileMinAgree(ctx: Context): Int =
        sp(ctx).getInt("tile_agree", BossCatalog.TILE_MIN_AGREE)
            .coerceIn(0, BossCatalog.TILE_ROWS * BossCatalog.TILE_COLS)

    fun setTileMinAgree(ctx: Context, v: Int) =
        sp(ctx).edit().putInt("tile_agree",
            v.coerceIn(0, BossCatalog.TILE_ROWS * BossCatalog.TILE_COLS)).apply()

    /** 동의한 조각들의 평균 점수 최소치 */
    fun tileMinScore(ctx: Context): Double =
        sp(ctx).getInt("tile_score", (BossCatalog.TILE_MIN_SCORE * 100).toInt())
            .coerceIn(50, 99) / 100.0

    fun setTileMinScore(ctx: Context, pct: Int) =
        sp(ctx).edit().putInt("tile_score", pct.coerceIn(50, 99)).apply()

    // ── 80R 안내 ──────────────────────────────────────────────────

    /** 80R 확정 후 몇 ms 뒤에 읽어줄지 */
    fun announceDelayMs(ctx: Context): Long =
        sp(ctx).getInt("announce_delay", 3000).coerceIn(0, 20000).toLong()

    fun setAnnounceDelayMs(ctx: Context, ms: Int) =
        sp(ctx).edit().putInt("announce_delay", ms.coerceIn(0, 20000)).apply()

    /** 사용자가 바꾼 기존 확정 멘트 */
    fun baseTexts(ctx: Context): Map<String, String> {
        val s = sp(ctx)
        val out = HashMap<String, String>()
        for (b in BossCatalog.INVASION_SPECIAL) {
            s.getString("t80_$b", null)?.takeIf { it.isNotBlank() }?.let { out[b] = it }
        }
        return out
    }

    fun setBaseText(ctx: Context, boss: String, text: String) =
        sp(ctx).edit().putString("t80_$boss", text.trim()).apply()

    /** 사용자가 바꾼 조건별 멘트 */
    fun condTexts(ctx: Context): Map<String, String> {
        val s = sp(ctx)
        val out = HashMap<String, String>()
        for (k in Predictor.TTS_80R_COND.keys) {
            s.getString("t80c_$k", null)?.takeIf { it.isNotBlank() }?.let { out[k] = it }
        }
        return out
    }

    fun setCondText(ctx: Context, key: String, text: String) =
        sp(ctx).edit().putString("t80c_$key", text.trim()).apply()

    fun resetTexts(ctx: Context) {
        val e = sp(ctx).edit()
        for (b in BossCatalog.INVASION_SPECIAL) e.remove("t80_$b")
        for (k in Predictor.TTS_80R_COND.keys) e.remove("t80c_$k")
        e.apply()
    }

    // ── 인식 기준 ─────────────────────────────────────────────────

    /** 보스별 기준값 보정 (% 단위) */
    fun thresholds(ctx: Context): Map<String, Int> {
        val s = sp(ctx)
        val out = HashMap<String, Int>()
        for (b in BossCatalog.watchList(tv.gapja.monitor.core.GameMode.INVASION) +
                BossCatalog.BOSS_NAMES) {
            val v = s.getInt("th_$b", -1)
            if (v in 1..99) out[b] = v
        }
        return out
    }

    fun setThreshold(ctx: Context, boss: String, pct: Int) =
        sp(ctx).edit().putInt("th_$boss", pct.coerceIn(1, 99)).apply()

    fun clearThreshold(ctx: Context, boss: String) =
        sp(ctx).edit().remove("th_$boss").apply()

    /** 깐깐 검사를 적용할 보스 (오인식이 생길 때만 추가) */
    fun strictBosses(ctx: Context): Set<String> =
        sp(ctx).getStringSet("strict", emptySet()) ?: emptySet()

    fun setStrictBosses(ctx: Context, set: Set<String>) =
        sp(ctx).edit().putStringSet("strict", set).apply()

    // ── 음성 ──────────────────────────────────────────────────────

    fun voiceEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("voice", true)

    fun setVoiceEnabled(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("voice", on).apply()

    /** 80라운드 안내 방식 (v4.8) — 침공 예상보스 이어 붙이기·태초 80R 에 적용 */
    const val VOICE80_MP3 = "mp3"
    const val VOICE80_TTS = "tts"

    /**
     * "mp3" = 저장된 mp3 로 알린다 (조각이 없으면 TTS) / "tts" = 내장 TTS 로 읽는다 (TTS 가 안 되면 mp3).
     * 처음 값은 기기에 따라 다르다: 뮤뮤(x86)는 mp3, 핸드폰은 내장 TTS.
     */
    fun voice80Mode(ctx: Context): String {
        val v = sp(ctx).getString("voice80_mode", null)
        if (v == VOICE80_MP3 || v == VOICE80_TTS) return v
        return if (AssetInstaller.deviceTemplateFolder() == "templates_mumu") VOICE80_MP3 else VOICE80_TTS
    }

    fun setVoice80Mode(ctx: Context, mode: String) =
        sp(ctx).edit().putString("voice80_mode", if (mode == VOICE80_TTS) VOICE80_TTS else VOICE80_MP3).apply()

    /** 읽기 속도 (0.5 ~ 2.0) */
    fun speechRate(ctx: Context): Float =
        sp(ctx).getInt("rate", 100).coerceIn(50, 200) / 100f

    fun setSpeechRate(ctx: Context, pct: Int) =
        sp(ctx).edit().putInt("rate", pct.coerceIn(50, 200)).apply()

    /** 보스 이름만 읽기 vs 전체 멘트 */
    fun speakBossName(ctx: Context): Boolean = sp(ctx).getBoolean("say_boss", true)

    fun setSpeakBossName(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("say_boss", on).apply()

    // ── 오버레이 ──────────────────────────────────────────────────

    fun overlayEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("overlay", true)

    fun setOverlayEnabled(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("overlay", on).apply()

    // ── 모드별 위치 (v4.9, 배포용 v2.1 이식) ───────────────────────────
    // 태초와 침공은 게임 화면의 보스 사진 자리가 조금 달라서, 보스 사진 줄 위치·크기와 80R 창을 모드마다 따로 저장한다.
    //   • 보스 사진 줄 (ov_x · ov_y · ov_size · ov_len): 태초 = 예전 키 그대로, 침공 = 뒤에 '_inv'
    //     (침공 값이 아직 없으면 태초 값을 그대로 쓴다)
    //   • 80R 창: 침공 = 예전 키(remain_*, 예전 2×2 '80R예상보스' 창 자리 그대로), 태초 = 'remain_n_*' (태초 80R 확정 보스 1마리)
    // OverlayService 가 지금 보여 줄 모드를 layoutInv 에 넣어 둔다.

    /** 지금 위치·크기를 읽고 쓰는 모드 — true 면 침공, false 면 태초 */
    @Volatile var layoutInv: Boolean = false

    private fun lk(base: String) = if (layoutInv) "${base}_inv" else base
    private fun lInt(ctx: Context, base: String, def: Int): Int {
        val s = sp(ctx)
        return if (layoutInv) s.getInt("${base}_inv", s.getInt(base, def)) else s.getInt(base, def)
    }

    /**
     * 처음 설치 때 태초 → 침공 위치조절을 두 단계로 다 맞췄는지.
     * 이 버전 이전에 이미 위치를 저장해 둔 사용자는 완료한 것으로 본다 (업데이트 후 두 단계를 다시 거치지 않게).
     */
    fun layoutSetupDone(ctx: Context): Boolean {
        val s = sp(ctx)
        return s.getBoolean("layout_setup_done", s.contains("ov_x") || s.contains("remain_w"))
    }
    fun setLayoutSetupDone(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("layout_setup_done", on).apply()

    fun overlayX(ctx: Context): Int = lInt(ctx, "ov_x", 16)

    /** 보스 사진 줄을 한 번이라도 옮겨 저장했는지 (아니면 처음엔 화면 오른쪽에 띄운다) */
    fun hasOverlayPos(ctx: Context): Boolean = sp(ctx).contains(lk("ov_x")) || sp(ctx).contains("ov_x")
    fun overlayY(ctx: Context): Int = lInt(ctx, "ov_y", 120)

    fun setOverlayPos(ctx: Context, x: Int, y: Int) =
        sp(ctx).edit().putInt(lk("ov_x"), x).putInt(lk("ov_y"), y).apply()

    /** 침공 특수보스(거대 전기로봇·악마 모노폴리·쌍둥이 슬라임) 사진 표시 — 꺼도 인식·80R 안내는 그대로 */
    fun showSpecial(ctx: Context): Boolean = sp(ctx).getBoolean("ov_special", true)

    fun setShowSpecial(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("ov_special", on).apply()

    /** 보스가 늘면 사진을 줄여서 정해 둔 길이 안에 전부 보이게 한다 */
    // 기본은 끔 — 내가 정한 크기를 그대로 지키고, 넘치면 줄을 바꿔 다 보이게 한다
    // (예전 키 ov_shrink 는 기본이 켬이라 너무 작아지는 문제가 있어 새 키로 바꿨다)
    fun autoShrink(ctx: Context): Boolean = sp(ctx).getBoolean("ov_shrink2", false)

    fun setAutoShrink(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("ov_shrink2", on).apply()

    /** 사진 배치 — true 면 세로로 쌓고, false 면 가로로 늘어놓는다 */
    fun overlayVertical(ctx: Context): Boolean = sp(ctx).getBoolean("ov_vertical", true)

    fun setOverlayVertical(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("ov_vertical", on).apply()

    /** 보스 사진 최대 지름(dp) — 보스가 적을 때의 크기 */
    fun overlayMaxDp(ctx: Context): Int = lInt(ctx, "ov_size", 56).coerceIn(20, 160)

    fun setOverlayMaxDp(ctx: Context, dp: Int) =
        sp(ctx).edit().putInt(lk("ov_size"), dp.coerceIn(20, 160)).apply()

    /** 사진 줄의 최대 길이(dp) — 이 길이를 넘으면 자동 축소. 0 이면 화면 끝까지 */
    fun overlayLengthDp(ctx: Context): Int = lInt(ctx, "ov_len", 0).coerceIn(0, 4000)

    fun setOverlayLengthDp(ctx: Context, dp: Int) =
        sp(ctx).edit().putInt(lk("ov_len"), dp.coerceIn(0, 4000)).apply()

    /** 보스 사진 전체 표시 — 끄면 사진은 안 뜨고 음성만 나온다 */
    fun overlayShowAll(ctx: Context): Boolean = sp(ctx).getBoolean("ov_all", true)

    fun setOverlayShowAll(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("ov_all", on).apply()

    /** [음성만] 켜면 보스 사진·예상보스 4마리 사진을 숨기고 음성으로만 알린다 (v2.6) */
    fun voiceOnly(ctx: Context): Boolean = sp(ctx).getBoolean("ov_voice_only", false)

    /**
     * 보스볼륨 — 보스 알림 음성(보스 이름·위험 경보·80R 안내·남은 보스 안내) 크기 (0~100%, v3.8).
     * 폰의 미디어 볼륨에 곱해지는 비율이다. 100 = 지금까지와 같은 크기, 낮추면 그만큼 작아진다.
     */
    fun bossVolume(ctx: Context): Int = sp(ctx).getInt("boss_volume", 100).coerceIn(0, 100)

    fun setBossVolume(ctx: Context, pct: Int) =
        sp(ctx).edit().putInt("boss_volume", pct.coerceIn(0, 100)).apply()

    fun setVoiceOnly(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("ov_voice_only", on).apply()

    /** 보스흐림설정 — 보스 사진이 보이는 정도 (%). 100 = 또렷하게, 낮출수록 흐리게 (v2.6) */
    fun bossOpacity(ctx: Context): Int = sp(ctx).getInt("ov_opacity", 100).coerceIn(10, 100)

    fun setBossOpacity(ctx: Context, pct: Int) =
        sp(ctx).edit().putInt("ov_opacity", pct.coerceIn(10, 100)).apply()

    /** [캡처]·[조절] 버튼 묶음의 위치 (처음에는 화면 오른쪽 위) */
    fun chipX(ctx: Context, def: Int): Int = sp(ctx).getInt("chip_x", def)
    fun chipY(ctx: Context, def: Int): Int = sp(ctx).getInt("chip_y", def)

    fun setChipPos(ctx: Context, x: Int, y: Int) =
        sp(ctx).edit().putInt("chip_x", x).putInt("chip_y", y).apply()

    /**
     * [보스설정] 버튼을 한 번이라도 옮겼는지 (v4.4).
     * 옮기기 전에는 눈에 띄게 빨간 바탕으로 깜박이고, 한 번 옮기면 평소 모양으로 돌아간다.
     * (예전 버전에서 이미 옮겨 둔 위치가 있으면 옮긴 것으로 본다)
     */
    fun chipMoved(ctx: Context): Boolean =
        sp(ctx).getBoolean("chip_moved", false) || sp(ctx).contains("chip_x")

    fun setChipMoved(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("chip_moved", v).apply()

    // ── 남은 보스 예측 화면 (침공 70R 보스가 나온 뒤 후보 4마리) ──

    /** 남은 보스 4마리를 화면·음성으로 알려 줄지 */
    fun remainEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("remain_on", true)

    fun setRemainEnabled(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("remain_on", on).apply()

    /** 태초에서 태초 전용 보스 2마리가 확인되면 80R 보스를 화면·음성으로 미리 알려 줄지 (v4.1) */
    fun normal80Enabled(ctx: Context): Boolean = sp(ctx).getBoolean("normal80_on", true)

    fun setNormal80Enabled(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("normal80_on", on).apply()

    /** 70R 보스가 나온 뒤 몇 초 있다가 알려 줄지 (PC 미출현 팝업: 6초) */
    fun remainDelaySec(ctx: Context): Int = sp(ctx).getInt("remain_delay", 6).coerceIn(0, 60)

    fun setRemainDelaySec(ctx: Context, sec: Int) =
        sp(ctx).edit().putInt("remain_delay", sec.coerceIn(0, 60)).apply()

    /** 예측 화면을 몇 초 띄울지 (PC 미출현 팝업: 5초). 0 이면 80R 보스가 인식되거나 리셋될 때까지 계속 */
    fun remainShowSec(ctx: Context): Int = sp(ctx).getInt("remain_show", 5).coerceIn(0, 120)

    fun setRemainShowSec(ctx: Context, sec: Int) =
        sp(ctx).edit().putInt("remain_show", sec.coerceIn(0, 120)).apply()

    /** 예측 화면의 위치(px)와 크기(dp). 처음(저장 전)에는 null → 화면 위쪽 가운데에 가로 한 줄 */
    // 침공 = 예전 키 'remain_*', 태초 = 'remain_n_*' (v4.9)
    private fun rk(k: String) = if (layoutInv) "remain_$k" else "remain_n_$k"

    fun remainRect(ctx: Context): IntArray? {
        val s = sp(ctx)
        if (!s.contains(rk("w"))) return null
        return intArrayOf(s.getInt(rk("x"), 0), s.getInt(rk("y"), 0),
            s.getInt(rk("w"), 0), s.getInt(rk("h"), 0))
    }

    fun setRemainRect(ctx: Context, xPx: Int, yPx: Int, wDp: Int, hDp: Int) =
        sp(ctx).edit().putInt(rk("x"), xPx).putInt(rk("y"), yPx)
            .putInt(rk("w"), wDp).putInt(rk("h"), hDp).apply()

    // ── 능력치 알림 (v5.3) — 방깍 · 공증 · 공속 · 마법회복 ──

    /** 능력치 줄을 읽고 알릴지 (전체 스위치) */
    fun statEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("stat_on", true)
    fun setStatEnabled(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("stat_on", on).apply()

    // ── v5.8: 보스 사진 스타일 — 회전 스타일(가운데 큰 원) / 기존 스타일(사진 줄) ──

    const val STYLE_WHEEL = "wheel"
    const val STYLE_STRIP = "strip"
    /** v6.0 겹침 스타일 — 가운데만 크고 나머지는 같은 크기로 겹침 (개발자용) */
    const val STYLE_STACK = "stack"

    /**
     * 보스 사진 스타일. 앱을 처음 깔았으면 회전 스타일, 예전 버전에서 업데이트했으면 지금까지 쓰던 기존 스타일로 시작한다.
     * (한 번 정하면 저장해 두고, [위치조절 → 세부설정] 에서 바꾼다)
     */
    fun bossStyle(ctx: Context): String {
        val s = sp(ctx)
        s.getString("boss_style", null)?.let { if (it == STYLE_WHEEL || it == STYLE_STRIP || it == STYLE_STACK) return it }
        val fresh = try {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            pi.firstInstallTime == pi.lastUpdateTime
        } catch (_: Exception) { false }
        val v = if (fresh) STYLE_WHEEL else STYLE_STRIP
        s.edit().putString("boss_style", v).apply()
        return v
    }
    fun setBossStyle(ctx: Context, v: String) = sp(ctx).edit().putString("boss_style", v).apply()
    fun wheelStyle(ctx: Context): Boolean = bossStyle(ctx) == STYLE_WHEEL
    /** v6.0 동그란 사진 상자를 쓰는 스타일인지 (회전 · 겹침) — 아니면 기존 사진 줄 */
    fun circleStyle(ctx: Context): Boolean = bossStyle(ctx).let { it == STYLE_WHEEL || it == STYLE_STACK }
    fun stackStyle(ctx: Context): Boolean = bossStyle(ctx) == STYLE_STACK

    /**
     * v6.0 회전 · 겹침 스타일 상자 [왼쪽, 위, 오른쪽, 아래] (화면 비율) — 모드마다 · 세로/가로 화면마다 따로.
     * 침공 상자를 아직 안 정했으면 태초 상자를 쓴다. 없으면 null (예전 가운데 자리 · 크기로 만든다).
     */
    fun wheelBox(ctx: Context, landscape: Boolean): FloatArray? {
        val base = if (landscape) "wheel_box_l" else "wheel_box_p"
        val s = sp(ctx)
        return parseFloats(s.getString(lk(base), null) ?: s.getString(base, null), 4)
    }
    fun setWheelBox(ctx: Context, v: FloatArray?, landscape: Boolean) {
        val k = lk(if (landscape) "wheel_box_l" else "wheel_box_p")
        sp(ctx).edit().apply { if (v == null) remove(k) else putString(k, v.joinToString(",")) }.apply()
    }

    /** v6.0 겹침 정도 (%) — 스타일마다 따로. 0 = 딱 붙음 ~ 60 = 많이 겹침 */
    fun wheelOverlap(ctx: Context, stack: Boolean): Int =
        sp(ctx).getInt(if (stack) "stack_ov" else "wheel_ov",
            if (stack) tv.gapja.monitor.core.WheelGeom.STACK_OVERLAP_DEF else tv.gapja.monitor.core.WheelGeom.WHEEL_OVERLAP_DEF)
            .coerceIn(0, tv.gapja.monitor.core.WheelGeom.OVERLAP_MAX)
    fun setWheelOverlap(ctx: Context, stack: Boolean, v: Int) =
        sp(ctx).edit().putInt(if (stack) "stack_ov" else "wheel_ov", v.coerceIn(0, tv.gapja.monitor.core.WheelGeom.OVERLAP_MAX)).apply()

    /** 회전 스타일 — 가운데 원 위·아래로 보이는 칸 수 (4~6) */
    fun wheelSlots(ctx: Context): Int = sp(ctx).getInt("wheel_slots", 5).coerceIn(4, 6)
    fun setWheelSlots(ctx: Context, n: Int) = sp(ctx).edit().putInt("wheel_slots", n.coerceIn(4, 6)).apply()

    /** 회전 스타일 — 가운데 큰 원 지름 (dp, 모드마다 따로) */
    fun wheelSizeDp(ctx: Context): Int = lInt(ctx, "wheel_d", 76).coerceIn(WHEEL_MIN_DP, WHEEL_MAX_DP)
    fun setWheelSizeDp(ctx: Context, dp: Int) =
        sp(ctx).edit().putInt(lk("wheel_d"), dp.coerceIn(WHEEL_MIN_DP, WHEEL_MAX_DP)).apply()
    const val WHEEL_MIN_DP = 40
    const val WHEEL_MAX_DP = 160

    /** 회전 스타일 — 가운데 큰 원 자리 [x, y] (화면 비율, 모드마다 · 세로/가로 화면마다 따로). 없으면 null */
    fun wheelPos(ctx: Context, landscape: Boolean): FloatArray? {
        val base = if (landscape) "wheel_pos_l" else "wheel_pos_p"
        val s = sp(ctx)
        // 침공 자리를 아직 안 정했으면 태초 자리를 쓴다 (사진 줄과 같은 방식)
        return parseFloats(s.getString(lk(base), null) ?: s.getString(base, null), 2)
    }
    fun setWheelPos(ctx: Context, v: FloatArray?, landscape: Boolean) {
        val k = lk(if (landscape) "wheel_pos_l" else "wheel_pos_p")
        sp(ctx).edit().apply { if (v == null) remove(k) else putString(k, v.joinToString(",")) }.apply()
    }

    // ── v5.8: 게임 위 [보스설정] 메뉴에 보일 버튼 ──

    /** 메뉴 버튼 key — 순서대로 메뉴에 놓인다 */
    val MENU_KEYS = listOf("pause", "capture", "zone", "reset", "misfire", "mode", "speed", "voice", "snaps", "gallery")
    /** 처음에 꺼져 있는 버튼 (메인 화면 체크로 켠다) */
    private val MENU_OFF_DEFAULT = setOf("pause", "snaps", "gallery")

    fun menuBtnOn(ctx: Context, key: String): Boolean = sp(ctx).getBoolean("menu_$key", key !in MENU_OFF_DEFAULT)
    fun setMenuBtnOn(ctx: Context, key: String, on: Boolean) = sp(ctx).edit().putBoolean("menu_$key", on).apply()

    private fun parseFloats(s: String?, n: Int): FloatArray? {
        if (s.isNullOrBlank()) return null
        val parts = s.split(',')
        if (parts.size != n) return null
        return try { FloatArray(n) { parts[it].trim().toFloat() } } catch (_: Exception) { null }
    }

    /** 게임 위에 능력치 창(아이콘 + 숫자)을 보일지 */
    fun statShow(ctx: Context): Boolean = sp(ctx).getBoolean("stat_show", true)
    fun setStatShow(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("stat_show", on).apply()

    // ── v6.0 능력치 숫자 알림 (개발자용) — 구간 알림이 울릴 때 지금 숫자를 띄운다 · 공증 터짐은 빨간 숫자 ──

    fun statPopOn(ctx: Context): Boolean = sp(ctx).getBoolean("stat_pop_on", true)
    fun setStatPopOn(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("stat_pop_on", on).apply()

    /** 능력치 숫자 상자 (화면 비율 왼·위·오른·아래) — 세로/가로 화면마다 따로. 없으면 null (= 능력치 줄 바로 위) */
    fun statPopBox(ctx: Context, landscape: Boolean): FloatArray? =
        parseFloats(sp(ctx).getString(if (landscape) "stat_pop_box_l" else "stat_pop_box_p", null), 4)
    fun setStatPopBox(ctx: Context, v: FloatArray?, landscape: Boolean) {
        val k = if (landscape) "stat_pop_box_l" else "stat_pop_box_p"
        sp(ctx).edit().apply { if (v == null) remove(k) else putString(k, v.joinToString(",")) }.apply()
    }

    /** 이 능력치의 구간 소리를 쓸지 (사용 / 미사용) */
    fun statVoiceOn(ctx: Context, st: StatTiers.Stat): Boolean = sp(ctx).getBoolean("stat_voice_${st.key}", true)
    fun setStatVoiceOn(ctx: Context, st: StatTiers.Stat, on: Boolean) =
        sp(ctx).edit().putBoolean("stat_voice_${st.key}", on).apply()

    /** 이 능력치의 구간 목록 (안 바꿨으면 기본 구간 = 넣어 준 mp3 구간) */
    fun statTiers(ctx: Context, st: StatTiers.Stat): List<Int> {
        val s = sp(ctx).getString("stat_tiers_${st.key}", null) ?: return st.defaults
        val l = StatTiers.parseList(s)
        return if (l.isEmpty()) st.defaults else l
    }
    fun setStatTiers(ctx: Context, st: StatTiers.Stat, tiers: Collection<Int>) =
        sp(ctx).edit().putString("stat_tiers_${st.key}", StatTiers.joinList(tiers)).apply()

    /** 체크를 푼(읽지 않을) 구간들 */
    fun statTiersOff(ctx: Context, st: StatTiers.Stat): Set<Int> =
        StatTiers.parseList(sp(ctx).getString("stat_off_${st.key}", "")).toSet()
    fun statTierOn(ctx: Context, st: StatTiers.Stat, tier: Int): Boolean = tier !in statTiersOff(ctx, st)
    fun setStatTierOn(ctx: Context, st: StatTiers.Stat, tier: Int, on: Boolean) {
        val off = statTiersOff(ctx, st).toMutableSet()
        if (on) off.remove(tier) else off.add(tier)
        sp(ctx).edit().putString("stat_off_${st.key}", StatTiers.joinList(off)).apply()
    }
    fun setStatTiersOff(ctx: Context, st: StatTiers.Stat, off: Collection<Int>) =
        sp(ctx).edit().putString("stat_off_${st.key}", StatTiers.joinList(off)).apply()

    /** 구간·체크를 처음 상태로 */
    fun resetStatTiers(ctx: Context, st: StatTiers.Stat) =
        sp(ctx).edit().remove("stat_tiers_${st.key}").remove("stat_off_${st.key}").apply()

    /** 내려갈 때도 그 구간을 읽을지 (기본: 올라갈 때만) */
    fun statDownAlso(ctx: Context): Boolean = sp(ctx).getBoolean("stat_down", false)
    fun setStatDownAlso(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("stat_down", on).apply()

    /** 공증 터짐 알림 (공증이 한 번에 많이 떨어지면 = 마마 캐릭터가 죽음) */
    fun statCrashOn(ctx: Context): Boolean = sp(ctx).getBoolean("stat_crash_on", true)
    fun setStatCrashOn(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("stat_crash_on", on).apply()

    /** 공증 터짐 기준 — 한 번에 이만큼(%) 이상 떨어지면 */
    fun statCrashDrop(ctx: Context): Int =
        sp(ctx).getInt("stat_crash_drop", StatTiers.CRASH_DEFAULT).coerceIn(10, 100000)
    fun setStatCrashDrop(ctx: Context, v: Int) =
        sp(ctx).edit().putInt("stat_crash_drop", v.coerceIn(10, 100000)).apply()

    /** 목표 — 이 숫자 이상이면 게임 위 능력치 창의 숫자가 금색 (기본 방깍 700 · 공증 1200 · 공속 120 · 마법회복 550, 0 = 안 씀) (v5.5) */
    fun statGoal(ctx: Context, st: StatTiers.Stat): Int = sp(ctx).getInt("stat_goal_${st.key}", st.goal).coerceIn(0, 100000)
    fun setStatGoal(ctx: Context, st: StatTiers.Stat, v: Int) =
        sp(ctx).edit().putInt("stat_goal_${st.key}", v.coerceIn(0, 100000)).apply()

    /**
     * 능력치 창 위치·크기 (x, y px · 가로, 세로 dp) — 없으면 null (= 80R 예상보스 창 바로 아래, v5.4).
     * v5.4: 기본 자리가 바뀌어서 v5.3 때 저장한 자리는 한 번 지운다.
     */
    fun statRect(ctx: Context): IntArray? {
        val s = sp(ctx)
        if (s.getInt("stat_rect_ver", 0) < 2) {
            s.edit().remove("stat_rect_x").remove("stat_rect_y").remove("stat_rect_w").remove("stat_rect_h")
                .putInt("stat_rect_ver", 2).apply()
            return null
        }
        if (!s.contains("stat_rect_w")) return null
        return intArrayOf(s.getInt("stat_rect_x", 0), s.getInt("stat_rect_y", 0),
            s.getInt("stat_rect_w", 0), s.getInt("stat_rect_h", 0))
    }
    fun setStatRect(ctx: Context, xPx: Int, yPx: Int, wDp: Int, hDp: Int) =
        sp(ctx).edit().putInt("stat_rect_x", xPx).putInt("stat_rect_y", yPx)
            .putInt("stat_rect_w", wDp).putInt("stat_rect_h", hDp).putInt("stat_rect_ver", 2).apply()

    /** 80R 창 위치·크기 — 모드를 정해서 읽는다 (inv = 침공 80R 예상보스) (v5.4, 능력치 창 기본 자리용) */
    fun remainRectFor(ctx: Context, inv: Boolean): IntArray? {
        val s = sp(ctx)
        val p = if (inv) "remain_" else "remain_n_"
        if (!s.contains(p + "w")) return null
        return intArrayOf(s.getInt(p + "x", 0), s.getInt(p + "y", 0), s.getInt(p + "w", 0), s.getInt(p + "h", 0))
    }

    /** [위치조절] 설정 창 위치·크기 (x, y px · 가로 dp, 세로 dp — 세로 0 = 내용만큼) — 없으면 null (v5.4) */
    fun panelRect(ctx: Context): IntArray? {
        val s = sp(ctx)
        if (!s.contains("panel_w")) return null
        return intArrayOf(s.getInt("panel_x", 0), s.getInt("panel_y", 0), s.getInt("panel_w", 0), s.getInt("panel_h", 0))
    }
    fun setPanelRect(ctx: Context, xPx: Int, yPx: Int, wDp: Int, hDp: Int) =
        sp(ctx).edit().putInt("panel_x", xPx).putInt("panel_y", yPx).putInt("panel_w", wDp).putInt("panel_h", hDp).apply()

    // ── 보스설정 버튼 ──

    /** [보스설정] 버튼 크기(%) — 130 이 기본 */
    fun buttonScale(ctx: Context): Int = sp(ctx).getInt("btn_scale", 130).coerceIn(60, 200)

    fun setButtonScale(ctx: Context, pct: Int) =
        sp(ctx).edit().putInt("btn_scale", pct.coerceIn(60, 200)).apply()

    // ── 배속 · 위험 경보 ──

    /** 배속 고정 — 켜면 태초는 항상 2배속, 침공은 앞 30% 만 2배속으로 계산 (PC 기본값과 같다) */
    fun speedLock(ctx: Context): Boolean = sp(ctx).getBoolean("speed_lock", true)

    fun setSpeedLock(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("speed_lock", on).apply()

    /** 로비·모드 전환 글자를 게임 화면에 띄울지 (기본 끔 — 반복 표시 문제 테스트용, v2.0) */
    fun lobbyNotice(ctx: Context): Boolean = sp(ctx).getBoolean("lobby_notice", false)

    fun setLobbyNotice(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("lobby_notice", on).apply()

    /** 위험 경보 사용 */
    fun warningEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("warn_on", true)

    fun setWarningEnabled(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("warn_on", on).apply()

    /** 일반 보스 경보 목표 시간(초) */
    fun warnBase(ctx: Context, mode: GameMode): Int =
        if (mode == GameMode.NORMAL) sp(ctx).getInt("warn_base_n", PcDefaults.WARN_BASE_NORMAL)
        else sp(ctx).getInt("warn_base_i", PcDefaults.WARN_BASE_INVASION)

    fun setWarnBase(ctx: Context, mode: GameMode, sec: Int) =
        sp(ctx).edit().putInt(if (mode == GameMode.NORMAL) "warn_base_n" else "warn_base_i",
            sec.coerceIn(0, 3600)).apply()

    /** 보스별 개별 경보 시간(초) — 설정 안 했으면 PC 기본값 */
    fun warnSpecial(ctx: Context, mode: GameMode, boss: String): Int? {
        val key = (if (mode == GameMode.NORMAL) "warn_sp_n_" else "warn_sp_i_") + boss
        val def = (if (mode == GameMode.NORMAL) PcDefaults.WARN_SPECIAL_NORMAL else PcDefaults.WARN_SPECIAL_INVASION)[boss]
        val v = sp(ctx).getInt(key, Int.MIN_VALUE)
        return if (v == Int.MIN_VALUE) def else v
    }

    fun setWarnSpecial(ctx: Context, mode: GameMode, boss: String, sec: Int) =
        sp(ctx).edit().putInt((if (mode == GameMode.NORMAL) "warn_sp_n_" else "warn_sp_i_") + boss,
            sec.coerceIn(0, 3600)).apply()

    /** 그 보스의 경보 목표 시간(초) — PC schedule_warning 과 같은 규칙 */
    fun warnDelay(ctx: Context, mode: GameMode, boss: String): Int {
        val base = warnBase(ctx, mode)
        if (boss !in PcDefaults.WARN_SPECIAL_BOSSES) return base
        return warnSpecial(ctx, mode, boss) ?: base
    }

    /** 경보 시간을 PC 기본값으로 되돌린다 */
    fun resetWarnings(ctx: Context) {
        val e = sp(ctx).edit()
        e.remove("warn_base_n"); e.remove("warn_base_i")
        for (b in PcDefaults.WARN_SPECIAL_BOSSES) { e.remove("warn_sp_n_$b"); e.remove("warn_sp_i_$b") }
        e.apply()
    }

    // ── 인식용 사진: PC 사진 / 폰에서 새로 등록 ──

    /** true 면 앱에 넣은 PC 사진도 인식에 쓴다. false('새로 등록')면 내가 등록한 사진만 쓴다 */
    fun usePcTemplates(ctx: Context): Boolean = sp(ctx).getBoolean("use_pc_tpl", true)

    fun setUsePcTemplates(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("use_pc_tpl", on).putBoolean("tpl_asked", true).apply()

    /** 처음 실행할 때 'PC 사진 / 새로 등록' 을 물어봤는지 */
    fun templateSourceAsked(ctx: Context): Boolean = sp(ctx).getBoolean("tpl_asked", false)

    /** 내가 직접 캡처했거나 가져온 인식용 사진 파일 이름들 */
    fun userTemplates(ctx: Context): Set<String> =
        sp(ctx).getStringSet("user_tpls", emptySet())?.toSet() ?: emptySet()

    fun addUserTemplate(ctx: Context, name: String) {
        val set = userTemplates(ctx).toMutableSet(); set.add(name)
        sp(ctx).edit().putStringSet("user_tpls", set).apply()
    }

    fun clearUserTemplates(ctx: Context) = sp(ctx).edit().remove("user_tpls").apply()

    fun removeUserTemplate(ctx: Context, name: String) {
        val set = userTemplates(ctx).toMutableSet(); set.remove(name)
        sp(ctx).edit().putStringSet("user_tpls", set).apply()
    }

    /**
     * 보스 사진 줄 터치 통과 — 켜면 사진 위를 눌러도 게임이 눌리고(사진 고정), 끄면 사진을 끌어서 옮길 수 있다.
     * v3.7: 처음 값은 켬 (직접 바꾼 적이 있으면 그 값을 그대로 쓴다)
     */
    fun stripPassThrough(ctx: Context): Boolean = sp(ctx).getBoolean("strip_pass", true)

    fun setStripPassThrough(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("strip_pass", on).apply()

    /**
     * 인식 방식 — true 면 접근성(확인창 없음), false 면 화면 공유(빠름, 시작할 때 확인창).
     * v3.7: 처음 값은 폰·뮤뮤 모두 접근성 (안드로이드 11 이상일 때). 직접 바꾼 적이 있으면 그 값을 그대로 쓴다.
     */
    fun useA11y(ctx: Context): Boolean = sp(ctx).getBoolean("use_a11y",
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R)

    fun setUseA11y(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("use_a11y", on).apply()

    /** 찾아 둔 게임 앱 (운빨존많겜) — 다른 화면(뮤뮤 탭)에서도 게임 창을 알아보는 데 쓴다 */
    fun gamePackage(ctx: Context): String? = sp(ctx).getString("game_pkg", null)

    fun setGamePackage(ctx: Context, pkg: String?) = sp(ctx).edit().putString("game_pkg", pkg).apply()

    /**
     * [캡처] 후 바로 자르기 화면을 열지.
     * 기본은 끔 — 캡처만 '캡처함' 에 저장하고 게임 화면에 그대로 머문다.
     * (게임을 벗어나면 게임이 튕기거나 다시 접속되면서 인식한 보스가 초기화되는 일이 있어서)
     */
    fun cropRightAway(ctx: Context): Boolean = sp(ctx).getBoolean("crop_now", false)

    fun setCropRightAway(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("crop_now", on).apply()

    /**
     * 발열 줄이기(절전) — 기본 켬.
     *   • 검사 간격을 최소 0.3초로   • 내가 등록한 사진은 크기 비교를 3단계만
     *   • 보스를 찾은 뒤 8초, 로비에 있는 동안은 천천히 검사
     */
    fun powerSave(ctx: Context): Boolean = sp(ctx).getBoolean("power_save", true)

    fun setPowerSave(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("power_save", on).apply()

    /**
     * 자르기 네모의 위치·크기와 확대 배율을 기억한다 (보스 / 로비, 세로 / 가로 따로).
     * 값: "왼,위,오른,아래,배율" (사진 크기에 대한 0~1 비율)
     */
    fun cropBox(ctx: Context, key: String): FloatArray? {
        val v = sp(ctx).getString("crop_box_$key", null) ?: return null
        val a = v.split(',').mapNotNull { it.toFloatOrNull() }
        return if (a.size == 5) a.toFloatArray() else null
    }

    fun setCropBox(ctx: Context, key: String, v: FloatArray) =
        sp(ctx).edit().putString("crop_box_$key", v.joinToString(",")).apply()

    // ── 감시 구역 (v3.5) ──
    /** 값: "왼,위,오른,아래,가로(1)/세로(0)" — 화면에 대한 0~1 비율. 앱을 다시 켜도, 새 버전을 받아도 남는다 */
    fun zone(ctx: Context, key: String): FloatArray? {
        val v = sp(ctx).getString("zone_$key", null) ?: return null
        val a = v.split(',').mapNotNull { it.toFloatOrNull() }
        return if (a.size == 5) a.toFloatArray() else null
    }

    fun setZone(ctx: Context, key: String, v: FloatArray) =
        sp(ctx).edit().putString("zone_$key", v.joinToString(",")).apply()

    fun clearZone(ctx: Context, key: String) =
        sp(ctx).edit().remove("zone_$key").apply()

    /** [사진 추가] 를 누르면 사진첩에서 고를지(기본) 파일에서 고를지 */
    fun pickFromGallery(ctx: Context): Boolean = sp(ctx).getBoolean("pick_gallery", true)

    fun setPickFromGallery(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("pick_gallery", on).apply()

    /** 기본 자료(보스 사진·인식 사진·음성)를 앱에 풀어 둔 버전 */
    fun assetsVersion(ctx: Context): Int = sp(ctx).getInt("assets_ver", 0)

    fun setAssetsVersion(ctx: Context, v: Int) =
        sp(ctx).edit().putInt("assets_ver", v).apply()

    /** 마지막으로 풀어 놓은 기본 자료의 지문 (빌드할 때 깃허브 사진이 바뀌면 달라진다, v2.8) */
    fun assetsStamp(ctx: Context): String = sp(ctx).getString("assets_stamp", "") ?: ""

    fun setAssetsStamp(ctx: Context, v: String) =
        sp(ctx).edit().putString("assets_stamp", v).apply()

    // ── 결제 앱 보호 (v3.2) ─────────────────────────────────────

    /** 로비·보스가 이 시간(분) 동안 인식되지 않으면 감시를 자동으로 멈춘다 (0 = 끔) */
    fun idleStopMin(ctx: Context): Int = 0   // 자동 멈춤은 없앴다 — 멈춤·일시정지는 버튼으로만 (저장된 옛 값은 무시)

    fun setIdleStopMin(ctx: Context, v: Int) = sp(ctx).edit().putInt("idle_stop_min", v).apply()

    /** 결제·금융 앱이 열리면 감시를 멈출지 (접근성이 켜져 있을 때만 알아챈다) */
    fun stopOnSecureApp(ctx: Context): Boolean = false   // 결제 앱 자동 멈춤도 없앴다 (버튼으로만)

    fun setStopOnSecureApp(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("stop_secure_app", v).apply()

    // ── 새 버전 알림 (v3.0) ──────────────────────────────────────

    /** '이 버전 건너뛰기' 를 누른 버전 이름 (예: v3.1) — 그 버전은 다시 알리지 않는다 */
    fun skippedUpdate(ctx: Context): String = sp(ctx).getString("update_skip", "") ?: ""

    fun setSkippedUpdate(ctx: Context, tag: String) =
        sp(ctx).edit().putString("update_skip", tag).apply()

    // ── 깃허브 자동 저장 (v2.8) ──────────────────────────────────

    /** 깃허브 열쇠(토큰) — 이 기기 안에만 저장한다. 코드에는 넣지 않는다 */
    fun ghToken(ctx: Context): String = (sp(ctx).getString("gh_token", "") ?: "").trim()

    fun setGhToken(ctx: Context, v: String) =
        sp(ctx).edit().putString("gh_token", v.trim()).apply()

    /** 등록·삭제할 때 자동으로 깃허브에 맞출지 (열쇠가 있을 때만 동작) */
    fun ghSyncOn(ctx: Context): Boolean = sp(ctx).getBoolean("gh_sync_on", true)

    fun setGhSyncOn(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("gh_sync_on", on).apply()

    /** 깃허브에 맞추기를 기다리는 사진 이름들 (인터넷이 끊겨도 잊지 않게 저장해 둔다) */
    fun ghPending(ctx: Context): Set<String> = synchronized(ghLock) {
        sp(ctx).getStringSet("gh_pending", emptySet())?.toSet() ?: emptySet()
    }

    fun addGhPending(ctx: Context, names: Collection<String>) = synchronized(ghLock) {
        val set = ghPending(ctx).toMutableSet(); set.addAll(names)
        sp(ctx).edit().putStringSet("gh_pending", set).apply()
    }

    fun removeGhPending(ctx: Context, name: String) = synchronized(ghLock) {
        val set = ghPending(ctx).toMutableSet(); set.remove(name)
        sp(ctx).edit().putStringSet("gh_pending", set).apply()
    }

    /** 깃허브 자동 저장의 최근 결과 (메인 화면 표시용) */
    fun ghStatus(ctx: Context): String = sp(ctx).getString("gh_status", "") ?: ""

    fun setGhStatus(ctx: Context, v: String) =
        sp(ctx).edit().putString("gh_status", v).apply()

    private val ghLock = Any()
}
