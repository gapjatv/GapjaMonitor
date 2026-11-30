package tv.gapja.monitor

import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import tv.gapja.monitor.core.BossCatalog
import java.io.File

/**
 * 보스별 음성 바꾸기.
 *
 *   • 인식 음성 — 보스가 처음 나왔을 때 알려주는 소리 ("그런트", "샤먼" …)
 *   • 경보 음성 — 보스가 나온 뒤 위험 경보 시간에 울리는 소리 (경보음 · "변신주의" 등)
 *
 *   • 멘트 — 보스가 나왔을 때 읽을 문장을 직접 적는다 (MP3 없이 기계 음성으로 읽음, v1.8)
 *   • 80R 멘트 — 태초 80R 보스(나하투·반파이어·블랑카) 예고 때 읽을 문장 (v4.6)
 *
 *   • (v4.8) 맨 위 [80라운드 안내] 카드 — 안내 방식(mp3 / 내장 TTS), 침공 예상보스 미리 듣기,
 *     앞·뒤 문구 mp3 바꾸기. 보스 카드에는 '80R mp3'(태초) · '예상보스 목록'(침공) 줄이 있다.
 *
 * [변경] 으로 고른 MP3 는 따로 보관하고(voices_user / alarms_user) 원본은 건드리지 않는다.
 * [원본] 을 누르면 내가 지정한 파일을 지우고 앱에 들어 있던 원래 소리로 돌아간다.
 */
class VoiceActivity : AppCompatActivity() {

    private lateinit var col: LinearLayout
    private lateinit var speaker: Speaker

    /** 지금 파일을 고르는 대상 (보스, 경보인지) */
    private var picking: Pair<String, Boolean>? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** 지금 파일을 고르는 80R 안내 음성 칸 (v4.8) — 있으면 보스 음성이 아니라 이 칸에 넣는다 */
    private var pickingSlot: String? = null

    private val pickMp3 = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val slot = pickingSlot
        if (slot != null) {
            pickingSlot = null
            if (uri != null) setSlotFile(slot, uri)
            return@registerForActivityResult
        }
        val target = picking ?: return@registerForActivityResult
        picking = null
        if (uri != null) setFile(target.first, target.second, uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speaker = Speaker(this)
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#FF18222C")) }
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(24))
        }
        scroll.addView(col)
        setContentView(scroll)
        UiInsets.apply(scroll)
        build()
    }

    override fun onDestroy() {
        speaker.release()
        super.onDestroy()
    }

    private fun bosses(): List<String> =
        (BossCatalog.BOSS_NAMES + BossCatalog.INVASION_SPECIAL).distinct()

    private fun build() {
        col.removeAllViews()
        col.addView(UiInsets.backButton(this))
        col.addView(TextView(this).apply {
            text = "🎵 보스별 음성 · 멘트 바꾸기"
            setTextColor(Color.parseColor("#FF1ABC9C")); textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
        })
        col.addView(TextView(this).apply {
            text = "• 인식 음성: 보스가 처음 나왔을 때 알려주는 소리\n" +
                    "• 경보 음성: 보스가 나온 뒤 위험 경보 시간에 울리는 소리\n" +
                    "• 멘트: 보스가 나왔을 때 읽을 문장을 직접 적기 (예: \"그런트 나왔다 준비!\")\n" +
                    "• 80R 멘트: 태초 80R 보스 예고 때 읽을 문장 (나하투·반파이어·블랑카)\n" +
                    "  ※ 인식 음성에 내 MP3를 넣었다면 MP3가 먼저 재생됩니다.\n\n" +
                    "[변경] 을 누르고 MP3 파일을 고르면 그 보스에만 바로 적용됩니다. 파일 이름은 아무거나 괜찮아요.\n" +
                    "[원본] 을 누르면 앱에 들어 있던 원래 소리로 돌아갑니다. ▶ 는 미리 듣기."
            setTextColor(Color.parseColor("#FF8C9BA6")); textSize = 12f
            setPadding(0, dp(6), 0, dp(10))
        })
        addAnnounceCard()
        for (b in bosses()) addBoss(b)
    }

    // ── 80라운드 안내 (v4.8) ──────────────────────────────────────────

    /** 맨 위 카드 — 안내 방식(mp3 / 내장 TTS), 예상보스 미리 듣기, 앞·뒤 문구 mp3 바꾸기 */
    private fun addAnnounceCard() {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10).toFloat(); setColor(Color.parseColor("#FF2A3B4D"))
            }
        }
        card.addView(TextView(this).apply {
            text = "📣 80라운드 안내 (침공 예상보스 · 태초 80R)"
            setTextColor(Color.parseColor("#FFF1C40F")); textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = "뮤뮤처럼 내장 TTS(기계 음성)가 안 되는 기기는 [mp3로 알리기], 핸드폰처럼 TTS가 잘 되는 기기는 [내장 TTS로 읽기]를 고르세요. " +
                    "처음 값은 기기에 맞게 자동으로 정해집니다."
            setTextColor(Color.parseColor("#FF8C9BA6")); textSize = 12f
            setPadding(0, dp(4), 0, dp(6))
        })
        val mode = Prefs.voice80Mode(this)
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun modeBtn(label: String, value: String) = Button(this).apply {
            text = label; setTextColor(Color.WHITE); isAllCaps = false; textSize = 13f
            setBackgroundColor(Color.parseColor(if (mode == value) "#16A085" else "#3C4B5A"))
            setOnClickListener {
                Prefs.setVoice80Mode(this@VoiceActivity, value)
                Bus.log("📣 [80라운드 안내] 방식 → " + if (value == Prefs.VOICE80_MP3) "mp3로 알리기" else "내장 TTS로 읽기")
                Toast.makeText(this@VoiceActivity, "바꿨습니다", Toast.LENGTH_SHORT).show()
                build()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).also { it.setMargins(dp(2), 0, dp(2), 0) }
        }
        modeRow.addView(modeBtn(if (mode == Prefs.VOICE80_MP3) "✔ mp3로 알리기" else "mp3로 알리기", Prefs.VOICE80_MP3))
        modeRow.addView(modeBtn(if (mode == Prefs.VOICE80_TTS) "✔ 내장 TTS로 읽기" else "내장 TTS로 읽기", Prefs.VOICE80_TTS))
        card.addView(modeRow)
        card.addView(TextView(this).apply {
            text = "• mp3로 알리기: 저장된 mp3를 이어 붙여 알립니다. 없는 조각이 있으면 TTS로 대신합니다.\n" +
                    "• 내장 TTS로 읽기: 문장을 기계 음성으로 읽습니다. TTS를 못 쓰는 상태면 mp3로 대신합니다.\n" +
                    "• 침공 예상보스: \"80라운드 예상보스는\" → 남은 보스(확률 높은 순) → \"입니다\" → 가장 유력한 보스 → \"가장 높습니다\" (퍼센트는 말하지 않음)"
            setTextColor(Color.parseColor("#FFD5DEE6")); textSize = 12f
            setPadding(0, dp(8), 0, dp(6))
        })
        card.addView(Button(this).apply {
            text = "▶ 침공 예상보스 안내 미리 듣기 (양술사·쿨타임·보호막로봇·고기슬라임)"
            setTextColor(Color.WHITE); isAllCaps = false; textSize = 12f
            setBackgroundColor(Color.parseColor("#16A085"))
            setOnClickListener {
                if (!Prefs.voiceEnabled(this@VoiceActivity)) {
                    Toast.makeText(this@VoiceActivity, "음성 안내가 꺼져 있습니다 (메인 화면에서 켜 주세요)", Toast.LENGTH_LONG).show()
                } else {
                    speaker.previewRemaining(listOf("양술사", "쿨타임", "보호막로봇", "고기슬라임"))
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44)
            ).also { it.setMargins(0, dp(2), 0, dp(6)) }
        })
        card.addView(slotLine("앞 문구 \"${Speaker.PHRASE_REMAIN_INTRO}\"", Speaker.SLOT_INTRO, Speaker.PHRASE_REMAIN_INTRO))
        card.addView(slotLine("뒤 문구 \"${Speaker.PHRASE_REMAIN_END}\"", Speaker.SLOT_END, Speaker.PHRASE_REMAIN_END))
        card.addView(slotLine("가장 유력 \"${Speaker.PHRASE_REMAIN_TOP}\"", Speaker.SLOT_TOP, Speaker.PHRASE_REMAIN_TOP))
        col.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).also { it.setMargins(0, dp(4), 0, dp(10)) })
    }

    /** 한 줄: 칸 이름 + 상태 + ▶ + 변경 + 원본 — 80R 안내 음성 칸용 (boss 가 있으면 보스 카드 안의 줄) */
    private fun slotLine(label: String, key: String, fallbackText: String, boss: String? = null): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        val mine = Speaker.slotUser(this, key)
        val custom = mine.exists() && mine.length() > 0
        // 지금 실제로 재생될 파일 (목록 칸은 보스의 인식 음성까지 이어서 찾는다)
        val file: File? = if (boss != null && key.startsWith(Speaker.SLOT_LIST)) speaker.listVoiceFile(boss) else speaker.slotFile(key)
        val state = when {
            custom -> "내 파일 사용 중"
            file != null -> "기본 음성"
            else -> "기본 없음 (내장 TTS로 대신)"
        }
        row.addView(TextView(this).apply {
            text = "$label: $state"
            setTextColor(Color.parseColor(if (custom) "#FFF39C12" else "#FFD5DEE6")); textSize = 12f
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(small("▶", "#16A085") { speaker.preview(file, fallbackText) })
        row.addView(small("변경", "#2980B9") {
            pickingSlot = key
            try { pickMp3.launch(arrayOf("audio/*")) } catch (_: Exception) {
                pickingSlot = null
                Toast.makeText(this, "파일 고르기를 열 수 없습니다", Toast.LENGTH_SHORT).show()
            }
        })
        row.addView(small("원본", if (custom) "#C0392B" else "#3C4B5A") {
            if (!custom) {
                Toast.makeText(this, "이미 기본 음성입니다", Toast.LENGTH_SHORT).show()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("원본으로 되돌릴까요?")
                    .setMessage("$label 을(를) 앱에 들어 있던 원래 소리로 되돌립니다.\n(내가 넣은 파일은 지워집니다)")
                    .setPositiveButton("되돌리기") { _, _ ->
                        mine.delete()
                        Bus.log("🎵 [80라운드 안내] $key → 원본")
                        Toast.makeText(this, "원본으로 되돌렸습니다", Toast.LENGTH_SHORT).show()
                        build()
                    }
                    .setNegativeButton("취소", null)
                    .show()
            }
        })
        return row
    }

    /** 고른 mp3 를 칸에 넣는다 */
    private fun setSlotFile(key: String, uri: Uri) {
        val out = Speaker.slotUser(this, key)
        try {
            contentResolver.openInputStream(uri)?.use { ins -> out.outputStream().use { ins.copyTo(it) } }
            if (out.length() <= 800L) { out.delete(); throw IllegalStateException("too small") }
            Toast.makeText(this, "바꿨습니다", Toast.LENGTH_SHORT).show()
            Bus.log("🎵 [80라운드 안내] $key → 내 파일")
        } catch (e: Exception) {
            out.delete()
            Toast.makeText(this, "파일을 넣지 못했습니다 (너무 짧거나 읽을 수 없는 파일)", Toast.LENGTH_SHORT).show()
        }
        build()
    }

    private fun addBoss(boss: String) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10).toFloat(); setColor(Color.parseColor("#FF223040"))
            }
        }
        card.addView(TextView(this).apply {
            text = boss + if (BossCatalog.isSpecial(boss)) "  (침공특수보스)" else ""
            setTextColor(Color.WHITE); textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
        })
        card.addView(line(boss, alarm = false))
        card.addView(line(boss, alarm = true))
        card.addView(phraseLine(boss, r80 = false))
        if (boss in BossCatalog.NORMAL_ROUND_BOSSES) {
            card.addView(phraseLine(boss, r80 = true))
            // v4.8: 태초 80R 안내 mp3 (mp3로 알리기 방식일 때 재생)
            card.addView(slotLine("80R mp3", "${Speaker.SLOT_R80}$boss", Prefs.phrase80(this, boss)))
        }
        // v4.8: 침공 예상보스 목록에서 이 보스 이름을 읽는 소리
        if (boss in BossCatalog.INVASION_MAIN_POOL) {
            card.addView(slotLine("예상보스 목록", "${Speaker.SLOT_LIST}$boss", PcDefaults.VOICE_TEXT[boss] ?: boss, boss))
        }
        col.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).also { it.setMargins(0, dp(4), 0, dp(6)) })
    }

    /** 한 줄: 상태 글자 + ▶ + 변경 + 원본 */
    private fun line(boss: String, alarm: Boolean): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        val mine = if (alarm) Speaker.userAlarm(this, boss) else Speaker.userVoice(this, boss)
        val custom = mine.exists() && mine.length() > 0
        row.addView(TextView(this).apply {
            text = (if (alarm) "경보: " else "인식: ") + status(boss, alarm, custom)
            setTextColor(Color.parseColor(if (custom) "#FFF39C12" else "#FFD5DEE6")); textSize = 12f
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(small("▶", "#16A085") { play(boss, alarm) })
        row.addView(small("변경", "#2980B9") {
            picking = boss to alarm
            try { pickMp3.launch(arrayOf("audio/*")) } catch (_: Exception) {
                Toast.makeText(this, "파일 고르기를 열 수 없습니다", Toast.LENGTH_SHORT).show()
            }
        })
        row.addView(small("원본", if (custom) "#C0392B" else "#3C4B5A") { askRestore(boss, alarm, custom) })
        return row
    }

    /** 한 줄: 멘트(또는 80R 멘트) 글자 + ▶ + 수정 + 원본 */
    private fun phraseLine(boss: String, r80: Boolean): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        val mine = if (r80) Prefs.bossPhrase80(this, boss) else Prefs.bossPhrase(this, boss)
        val custom = mine.isNotBlank()
        val def = defaultPhrase(boss, r80)
        val mp3First = !r80 && Speaker.userVoice(this, boss).let { it.exists() && it.length() > 0 }
        row.addView(TextView(this).apply {
            text = (if (r80) "80R: " else "멘트: ") +
                    (if (custom) "\"$mine\"" else "기본 \"$def\"") +
                    (if (custom && mp3First) "  (내 MP3가 먼저 재생됨)" else "")
            setTextColor(Color.parseColor(if (custom) "#FFF39C12" else "#FFD5DEE6")); textSize = 12f
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(small("▶", "#16A085") { speaker.preview(null, mine.ifBlank { def }) })
        row.addView(small("수정", "#2980B9") { editPhrase(boss, r80) })
        row.addView(small("원본", if (custom) "#C0392B" else "#3C4B5A") {
            if (!custom) {
                Toast.makeText(this, "이미 기본 멘트입니다", Toast.LENGTH_SHORT).show()
            } else {
                if (r80) Prefs.setBossPhrase80(this, boss, "") else Prefs.setBossPhrase(this, boss, "")
                Bus.log("💬 [멘트] $boss ${if (r80) "80R " else ""}멘트 → 기본")
                Toast.makeText(this, "기본 멘트로 되돌렸습니다", Toast.LENGTH_SHORT).show()
                build()
            }
        })
        return row
    }

    private fun defaultPhrase(boss: String, r80: Boolean): String =
        if (r80) Prefs.default80Phrase(boss) else PcDefaults.VOICE_TEXT[boss] ?: boss

    /** 멘트 고치기 창 */
    private fun editPhrase(boss: String, r80: Boolean) {
        val cur = (if (r80) Prefs.bossPhrase80(this, boss) else Prefs.bossPhrase(this, boss))
            .ifBlank { defaultPhrase(boss, r80) }
        val input = android.widget.EditText(this).apply {
            setText(cur); setSelection(cur.length)
            setSingleLine(false); maxLines = 3
            hint = defaultPhrase(boss, r80)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(6), dp(20), 0)
            addView(input)
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("'$boss' ${if (r80) "80R 예고" else "등장"} 멘트")
            .setMessage(if (r80) "태초 80R 에 이 보스가 남았을 때 읽을 문장입니다." else "이 보스가 나왔을 때 읽을 문장입니다.")
            .setView(box)
            .setPositiveButton("저장") { _, _ ->
                val t = input.text.toString().trim()
                // 기본과 같은 글이면 따로 저장하지 않는다 (기본이 바뀌면 같이 따라가게)
                val v = if (t == defaultPhrase(boss, r80)) "" else t
                if (r80) Prefs.setBossPhrase80(this, boss, v) else Prefs.setBossPhrase(this, boss, v)
                Bus.log("💬 [멘트] $boss ${if (r80) "80R " else ""}멘트 → " + (if (v.isBlank()) "기본" else "\"$v\""))
                Toast.makeText(this, "저장했습니다", Toast.LENGTH_SHORT).show()
                build()
            }
            .setNeutralButton("미리 듣기", null)
            .setNegativeButton("취소", null)
            .create()
        dlg.setOnShowListener {
            // 미리 듣기는 창을 닫지 않는다
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                speaker.preview(null, input.text.toString().ifBlank { defaultPhrase(boss, r80) })
            }
        }
        dlg.show()
    }

    private fun small(t: String, color: String, act: () -> Unit) = Button(this).apply {
        text = t; setTextColor(Color.WHITE); isAllCaps = false; textSize = 12f
        minWidth = 0; minimumWidth = 0; setPadding(dp(8), 0, dp(8), 0)
        setBackgroundColor(Color.parseColor(color))
        setOnClickListener { act() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36))
            .also { it.setMargins(dp(3), 0, 0, 0) }
    }

    private fun status(boss: String, alarm: Boolean, custom: Boolean): String {
        if (custom) return "내 파일 사용 중"
        return if (alarm) {
            when {
                AssetInstaller.alarmFile(this, boss).exists() -> "기본 경보음"
                PcDefaults.WARN_TEXT[boss] != null -> "기본 멘트 \"${PcDefaults.WARN_TEXT[boss]}\""
                else -> "기본 없음"
            }
        } else {
            if (speaker.bossVoiceFile(boss) != null) "기본 음성" else "기본 (기계 음성)"
        }
    }

    private fun play(boss: String, alarm: Boolean) {
        if (alarm) {
            val mine = Speaker.userAlarm(this, boss)
            val f = when {
                mine.exists() -> mine
                AssetInstaller.alarmFile(this, boss).exists() -> AssetInstaller.alarmFile(this, boss)
                else -> PcDefaults.WARN_TEXT[boss]?.let { File(File(filesDir, "voices"), "$it.mp3") }
            }
            speaker.preview(f, PcDefaults.WARN_TEXT[boss])
        } else {
            // 내 MP3 > 내 멘트 > 기본 음성 순서 (실제 알림과 같게)
            val mine = Speaker.userVoice(this, boss)
            val phrase = Prefs.bossPhrase(this, boss)
            if (!(mine.exists() && mine.length() > 0) && phrase.isNotBlank()) speaker.preview(null, phrase)
            else speaker.preview(speaker.bossVoiceFile(boss), PcDefaults.VOICE_TEXT[boss] ?: boss)
        }
    }

    private fun setFile(boss: String, alarm: Boolean, uri: Uri) {
        val out = if (alarm) Speaker.userAlarm(this, boss) else Speaker.userVoice(this, boss)
        try {
            contentResolver.openInputStream(uri)?.use { ins -> out.outputStream().use { ins.copyTo(it) } }
            Toast.makeText(this, "$boss ${if (alarm) "경보" else "인식"} 음성을 바꿨습니다", Toast.LENGTH_SHORT).show()
            Bus.log("🎵 [음성 바꾸기] $boss ${if (alarm) "경보" else "인식"} 음성 → 내 파일")
        } catch (e: Exception) {
            out.delete()
            Toast.makeText(this, "파일을 넣지 못했습니다", Toast.LENGTH_SHORT).show()
        }
        build()
    }

    private fun askRestore(boss: String, alarm: Boolean, custom: Boolean) {
        val kind = if (alarm) "경보" else "인식"
        AlertDialog.Builder(this)
            .setTitle("원본으로 되돌릴까요?")
            .setMessage("'$boss' $kind 음성을 앱에 들어 있던 원래 소리로 되돌립니다." +
                    if (custom) "\n(내가 넣은 파일은 지워집니다)" else "")
            .setPositiveButton("되돌리기") { _, _ ->
                restore(boss, alarm)
                Toast.makeText(this, "원본으로 되돌렸습니다", Toast.LENGTH_SHORT).show()
                build()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    /** 내가 지정한 파일을 지우고, [MP3 추가] 로 덮어썼을 수 있는 기본 파일도 앱 원본으로 되살린다 */
    private fun restore(boss: String, alarm: Boolean) {
        if (alarm) {
            Speaker.userAlarm(this, boss).delete()
            copyAsset("alarms/$boss.mp3", AssetInstaller.alarmFile(this, boss))
        } else {
            Speaker.userVoice(this, boss).delete()
            val text = PcDefaults.VOICE_TEXT[boss] ?: boss
            val dir = File(filesDir, "voices")
            for (n in listOf(boss, text).distinct()) {
                val f = File(dir, "$n.mp3")
                if (!copyAsset("voices/$n.mp3", f)) f.delete()   // 앱에 없던 파일이면 [MP3 추가] 로 넣은 것 — 지운다
            }
        }
        Bus.log("🎵 [음성 바꾸기] $boss ${if (alarm) "경보" else "인식"} 음성 → 원본")
    }

    private fun copyAsset(path: String, out: File): Boolean = try {
        assets.open(path).use { ins -> out.outputStream().use { ins.copyTo(it) } }; true
    } catch (_: Exception) { false }
}
