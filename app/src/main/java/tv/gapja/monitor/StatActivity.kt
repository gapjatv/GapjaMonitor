package tv.gapja.monitor

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import tv.gapja.monitor.core.StatTiers

/**
 * 능력치 알림 설정 (v5.3) — 방깍 · 공증 · 공속 · 마법회복.
 *
 *   • 능력치마다 음성 사용 / 미사용
 *   • 구간마다 체크 — 체크한 구간만 그 숫자 '이상' 이 되었을 때 한 번 읽는다
 *     (예: 마법회복 250 이상 ~ 300 미만이면 "마법회복250")
 *   • 구간마다 ▶ 미리 듣기 · [변경] 내 mp3 로 바꾸기 · [원본] 되돌리기 · 구간 추가 / 삭제
 *   • 공증 터짐 — 공증이 한 번에 정해 둔 만큼(기본 250) 이상 떨어지면 알림 (마마 캐릭터가 죽은 것)
 *   • 목표 (v5.5) — 이 숫자 이상이면 게임 위 능력치 창의 숫자가 금색 (기본 방깍 700 · 공증 1200 · 공속 120 · 마법회복 550)
 *
 * [변경] 으로 고른 mp3 는 stat_voices_user 에 따로 보관하고 원본은 건드리지 않는다.
 */
class StatActivity : AppCompatActivity() {

    private lateinit var col: LinearLayout
    private lateinit var speaker: Speaker

    /** 지금 파일을 고르는 대상 (mp3 파일 이름, 예: 공증500.mp3) */
    private var pickingName: String? = null

    /** 펼쳐 둔 능력치 (구간 목록이 길어서 하나씩 펼친다) */
    private var openKey: String? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val pickMp3 = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val name = pickingName ?: return@registerForActivityResult
        pickingName = null
        if (uri != null) setFile(name, uri)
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
        Bus.settingsChanged()
        super.onDestroy()
    }

    private fun build() {
        col.removeAllViews()
        col.addView(UiInsets.backButton(this))
        col.addView(TextView(this).apply {
            text = "📊 능력치 알림 (방깍 · 공증 · 공속 · 마법회복)"
            setTextColor(Color.parseColor("#FF1ABC9C")); textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
        })
        col.addView(small(
            "게임 화면 아래쪽 능력치 줄(아이콘 + 숫자)을 1초에 한 번 읽습니다.\n" +
            "• 숫자가 체크한 구간 '이상' 이 되면 그 구간 소리를 한 번 읽어요. 예) 마법회복 250 이상 ~ 300 미만 → \"마법회복250\"\n" +
            "• 같은 숫자를 2번 연속 읽어야 확정합니다 (숫자가 바뀌며 튀어나오는 순간은 거름).\n" +
            "• 룰렛 등에 가려서 안 보이면 이전 값을 그대로 두고, 다시 보였을 때 바뀌었으면 그때 알립니다.\n" +
            "• 능력치가 아직 없으면 아이콘도 없습니다. 생기면 그때부터 읽어요. 아이콘 순서·자리가 바뀌어도 괜찮습니다.\n" +
            "• 떨어졌다가 다시 올라오면 그 구간을 또 알려 줍니다 (같은 구간이 5초 안에 반복될 때만 막음).\n" +
            "• 🏅 목표 이상이 되면 게임 위 능력치 창의 숫자가 금색으로 바뀝니다 (기본: 방깍 700 · 공증 1200 · 공속 120 · 마법회복 550).\n" +
            "• 80R 보스까지 인식되면 그때의 능력치를 판 기록과 함께 서버(구글 시트)에 남깁니다.\n" +
            "• 능력치 줄은 자리를 정해 두지 않고 화면 아래쪽(세로 40~97%) 어디에 있든 아이콘 모양으로 찾습니다.\n" +
            "  핸드폰·태블릿처럼 화면 비율이 달라 아이콘 크기가 달라도 여러 크기로 맞춰 보고 맞는 크기를 기억해요.\n" +
            "• 뮤뮤는 세로 화면에서 가장 잘 읽힙니다. 가로 모드 안의 작은 세로 게임은 숫자가 작아 잘 안 읽힐 수 있어요."
        ))

        col.addView(check("능력치 알림 켜기", Prefs.statEnabled(this)) { Prefs.setStatEnabled(this, it) })
        col.addView(check("게임 위 능력치 화면 보이기 (위치·크기는 게임 위 [위치조절])", Prefs.statShow(this)) {
            Prefs.setStatShow(this, it)
        })
        col.addView(check("내려갈 때도 그 구간 읽기 (기본: 올라갈 때만)", Prefs.statDownAlso(this)) {
            Prefs.setStatDownAlso(this, it)
        })

        addCrashCard()
        for (st in StatTiers.ALL) addStatCard(st)
    }

    // ── 공증 터짐 ─────────────────────────────────────────────────

    private fun addCrashCard() {
        val card = card("#FF3B2A2A")
        card.addView(title("💥 공증 터짐 (마마 캐릭터가 죽었을 때)", "#FFFF7675"))
        card.addView(small("공증이 한 번에 아래 숫자(%) 이상 떨어지면 알립니다. 게임 위 능력치 창의 공증 숫자도 잠깐 빨갛게 바뀝니다."))
        card.addView(check("공증 터짐 알림 사용", Prefs.statCrashOn(this)) { Prefs.setStatCrashOn(this, it) })
        val row = hrow()
        row.addView(TextView(this).apply { text = "떨어진 양 "; setTextColor(Color.WHITE); textSize = 13f })
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(Prefs.statCrashDrop(this@StatActivity).toString())
            setTextColor(Color.WHITE); textSize = 15f
            gravity = Gravity.CENTER
            setSingleLine(true)
        }
        row.addView(et, LinearLayout.LayoutParams(dp(90), LinearLayout.LayoutParams.WRAP_CONTENT))
        row.addView(TextView(this).apply { text = "% 이상  "; setTextColor(Color.WHITE); textSize = 13f })
        row.addView(btn("저장", "#16A085") {
            val v = et.text.toString().trim().toIntOrNull()
            if (v == null || v < 10) { toast("10 이상 숫자를 넣어 주세요"); return@btn }
            Prefs.setStatCrashDrop(this, v)
            toast("공증이 ${Prefs.statCrashDrop(this)}% 이상 떨어지면 알립니다")
        })
        card.addView(row)
        card.addView(voiceRow(Speaker.STAT_CRASH_FILE, "공증 터짐 소리", "공증 터짐") { speaker.statCrashFile() })
        col.addView(card, cardLp())
    }

    // ── 능력치별 ────────────────────────────────────────────────────

    private fun addStatCard(st: StatTiers.Stat) {
        val card = card("#FF223040")
        val opened = openKey == st.key
        val tiers = Prefs.statTiers(this, st)
        val off = Prefs.statTiersOff(this, st)
        val onCount = tiers.count { it !in off }
        val head = TextView(this).apply {
            val goal = Prefs.statGoal(this@StatActivity, st)
            text = "${if (opened) "▼" else "▶"}  ${st.label} (${st.fullName})  ·  구간 ${tiers.size}개 중 ${onCount}개 체크" +
                    (if (goal > 0) "  · 🏅목표 $goal${if (st.pct) "%" else ""}" else "") +
                    if (Prefs.statVoiceOn(this@StatActivity, st)) "" else "  · 음성 꺼짐"
            setTextColor(Color.parseColor("#FFF1C40F")); textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(4))
            setOnClickListener { openKey = if (opened) null else st.key; build() }
        }
        card.addView(head)
        if (opened) {
            card.addView(check("${st.label} 음성 사용", Prefs.statVoiceOn(this, st)) {
                Prefs.setStatVoiceOn(this, st, it); build()
            })
            // v5.5: 목표 (이 숫자 이상이면 능력치 창 숫자가 금색)
            val gRow = hrow()
            gRow.addView(TextView(this).apply { text = "🏅 목표 "; setTextColor(Color.parseColor("#FFFFC72C")); textSize = 13f })
            val gEt = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(Prefs.statGoal(this@StatActivity, st).toString())
                setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER
                setSingleLine(true)
            }
            gRow.addView(gEt, LinearLayout.LayoutParams(dp(90), LinearLayout.LayoutParams.WRAP_CONTENT))
            gRow.addView(TextView(this).apply {
                text = "${if (st.pct) "%" else ""} 이상이면 금색  "; setTextColor(Color.WHITE); textSize = 12f
            })
            gRow.addView(btn("저장", "#B7950B") {
                val v = gEt.text.toString().trim().toIntOrNull()
                if (v == null || v < 0) { toast("숫자를 넣어 주세요 (0 = 금색 표시 안 함)"); return@btn }
                Prefs.setStatGoal(this, st, v)
                toast(if (v == 0) "${st.label} 금색 표시를 쓰지 않습니다" else "${st.label} ${v} 이상이면 금색으로 보입니다")
                build()
            })
            gRow.addView(btn("기본", "#7F8C8D") {
                Prefs.setStatGoal(this, st, st.goal)
                toast("${st.label} 목표를 기본값 ${st.goal} 으로 되돌렸습니다")
                build()
            })
            card.addView(gRow)
            val r = hrow()
            r.addView(btn("모두 체크", "#2C3E50") { Prefs.setStatTiersOff(this, st, emptyList()); build() }, weight())
            r.addView(btn("모두 해제", "#2C3E50") { Prefs.setStatTiersOff(this, st, tiers); build() }, weight())
            r.addView(btn("기본 구간으로", "#7F8C8D") {
                AlertDialog.Builder(this)
                    .setMessage("${st.label} 구간과 체크를 처음 상태로 되돌릴까요?\n(내가 바꾼 mp3 는 그대로 둡니다)")
                    .setPositiveButton("되돌리기") { _, _ -> Prefs.resetStatTiers(this, st); build() }
                    .setNegativeButton("취소", null).show()
            }, weight())
            card.addView(r)
            for (t in tiers) card.addView(tierRow(st, t, t !in off))
            // 구간 추가
            val add = hrow()
            val et = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                hint = "숫자"; setHintTextColor(Color.parseColor("#FF7F8C8D"))
                setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER
                setSingleLine(true)
            }
            add.addView(et, LinearLayout.LayoutParams(dp(90), LinearLayout.LayoutParams.WRAP_CONTENT))
            add.addView(btn("＋ 구간 추가", "#2980B9") {
                val v = et.text.toString().trim().toIntOrNull()
                if (v == null || v <= 0) { toast("숫자를 넣어 주세요"); return@btn }
                if (v in tiers) { toast("이미 있는 구간입니다"); return@btn }
                Prefs.setStatTiers(this, st, tiers + v)
                Prefs.setStatTierOn(this, st, v, true)
                toast("${st.label} $v 구간을 넣었습니다 (mp3 가 없으면 내장 TTS 로 읽어요)")
                build()
            })
            card.addView(add)
        }
        col.addView(card, cardLp())
    }

    private fun tierRow(st: StatTiers.Stat, tier: Int, on: Boolean): View {
        val row = hrow()
        row.addView(CheckBox(this).apply {
            text = "${st.label} $tier${if (st.pct) "%" else ""} 이상"
            setTextColor(Color.WHITE); textSize = 13f
            isChecked = on
            setOnCheckedChangeListener { _, v -> Prefs.setStatTierOn(this@StatActivity, st, tier, v) }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val name = Speaker.statFileName(st, tier)
        val mine = Speaker.statUser(this, name).let { it.exists() && it.length() > 800L }
        val hasAny = speaker.statVoiceFile(st, tier) != null
        row.addView(TextView(this).apply {
            text = if (mine) "내 파일" else if (hasAny) "" else "TTS"
            setTextColor(Color.parseColor(if (mine) "#FF1ABC9C" else "#FF7F8C8D")); textSize = 10f
            setPadding(0, 0, dp(4), 0)
        })
        row.addView(miniBtn("▶", "#16A085") { speaker.preview(speaker.statVoiceFile(st, tier), "${st.label} $tier") })
        row.addView(miniBtn("변경", "#8E44AD") { pickingName = name; pickMp3.launch(arrayOf("audio/*")) })
        if (mine) row.addView(miniBtn("원본", "#7F8C8D") { Speaker.statUser(this, name).delete(); toast("원본으로 되돌렸습니다"); build() })
        if (tier !in st.defaults) row.addView(miniBtn("삭제", "#C0392B") {
            Prefs.setStatTiers(this, st, Prefs.statTiers(this, st) - tier)
            build()
        })
        return row
    }

    /** 공증 터짐처럼 구간이 아닌 소리 한 줄 */
    private fun voiceRow(name: String, label: String, ttsText: String, file: () -> java.io.File?): View {
        val row = hrow()
        val mine = Speaker.statUser(this, name).let { it.exists() && it.length() > 800L }
        row.addView(TextView(this).apply {
            text = label + if (mine) "  (내 파일)" else ""
            setTextColor(Color.WHITE); textSize = 13f
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(miniBtn("▶", "#16A085") { speaker.preview(file(), ttsText) })
        row.addView(miniBtn("변경", "#8E44AD") { pickingName = name; pickMp3.launch(arrayOf("audio/*")) })
        if (mine) row.addView(miniBtn("원본", "#7F8C8D") { Speaker.statUser(this, name).delete(); toast("원본으로 되돌렸습니다"); build() })
        return row
    }

    /** 고른 mp3 를 넣는다 */
    private fun setFile(name: String, uri: Uri) {
        val out = Speaker.statUser(this, name)
        try {
            contentResolver.openInputStream(uri)?.use { ins -> out.outputStream().use { ins.copyTo(it) } }
            if (out.length() <= 800L) { out.delete(); throw IllegalStateException("too small") }
            toast("바꿨습니다")
            Bus.log("🎵 [능력치 알림] ${name.removeSuffix(".mp3")} → 내 파일")
        } catch (e: Exception) {
            out.delete()
            toast("파일을 넣지 못했습니다 (너무 짧거나 읽을 수 없는 파일)")
        }
        build()
    }

    // ── 화면 조각 ────────────────────────────────────────────────

    private fun card(color: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.parseColor(color)) }
    }

    private fun cardLp() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .also { it.topMargin = dp(10) }

    private fun title(t: String, color: String) = TextView(this).apply {
        text = t; setTextColor(Color.parseColor(color)); textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
    }

    private fun small(t: String) = TextView(this).apply {
        text = t; setTextColor(Color.parseColor("#FF8C9BA6")); textSize = 12f
        setPadding(0, dp(6), 0, dp(6))
        setLineSpacing(0f, 1.2f)
    }

    private fun hrow() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun weight() = LinearLayout.LayoutParams(0, dp(38), 1f).also { it.setMargins(dp(2), dp(2), dp(2), dp(2)) }

    private fun check(t: String, v: Boolean, on: (Boolean) -> Unit) = CheckBox(this).apply {
        text = t; setTextColor(Color.WHITE); textSize = 14f
        isChecked = v
        setOnCheckedChangeListener { _, b -> on(b); Bus.settingsChanged() }
    }

    private fun btn(t: String, color: String, on: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; setTextColor(Color.WHITE); textSize = 12f
        setBackgroundColor(Color.parseColor(color))
        minHeight = 0; minimumHeight = 0
        setOnClickListener { on() }
    }

    private fun miniBtn(t: String, color: String, on: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; setTextColor(Color.WHITE); textSize = 11f
        setBackgroundColor(Color.parseColor(color))
        minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setPadding(dp(8), 0, dp(8), 0)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32))
            .also { it.setMargins(dp(2), dp(2), dp(2), dp(2)) }
        setOnClickListener { on() }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
