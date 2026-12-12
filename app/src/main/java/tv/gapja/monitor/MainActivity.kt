package tv.gapja.monitor

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import org.opencv.android.OpenCVLoader
import tv.gapja.monitor.core.BossCatalog
import tv.gapja.monitor.core.GameMode

/**
 * 메인 화면 — 시작 버튼 하나, 모드 버튼 하나(PC판처럼), 꼭 필요한 설정만.
 *
 * XML 레이아웃 없이 코드로 화면을 만든다.
 * 자주 안 쓰는 설정(인식 세부값, 기록 주고받기 등)은 맨 아래 '고급 설정'에 접어 둔다.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var templates: TemplateStore
    private lateinit var seqRepo: SeqRepo
    private lateinit var speaker: Speaker

    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var resView: TextView
    private lateinit var startBtn: Button

    private var mode = GameMode.INVASION
    private var modeBtn: Button? = null
    private var sourceView: TextView? = null
    private var snapsBtn: Button? = null
    /** 처음 준비 — 권한 2가지 상태 (다른 앱 위에 표시 · 접근성) */
    private var permView: TextView? = null
    private var methodView: TextView? = null
    private var projBtn: Button? = null
    private var a11yBtn: Button? = null
    private var a11yOnBtn: Button? = null
    private var findGameBtn: Button? = null
    private var diagBtn: Button? = null
    /** v5.8: 감시 중에만 보이는 [⏸ 일시정지] / [▶ 재개] */
    private var pauseBtn: Button? = null
    /** 배속 고정 ⇄ 자동 버튼 (게임 위 [보스설정] 에서 바꿔도 글자가 맞게) */
    private var speedLockBtn: Button? = null
    /** v5.8: 보스 사진 스타일 버튼 · 스타일별 설정 묶음 */
    private var styleWheelBtn: Button? = null
    private var styleStripBtn: Button? = null
    /** v6.0 겹침 스타일 버튼 */
    private var styleStackBtn: Button? = null
    private var wheelBox: LinearLayout? = null
    private var stripBox: LinearLayout? = null
    private val wheelSlotBtns = ArrayList<Pair<Int, Button>>()

    /**
     * 화면(디스플레이) 진단 — 뮤뮤처럼 탭마다 화면이 따로인 환경에서
     * 게임이 몇 번 화면에 있고 보스 사진이 몇 번 화면에 붙었는지 로그에 남긴다.
     */
    private fun diagnoseDisplays() {
        Bus.log("🖥 ── 화면 진단 ──")
        try {
            val dm = getSystemService(android.hardware.display.DisplayManager::class.java)
            for (d in dm.displays) {
                val f = d.flags
                val tags = buildList {
                    if (f and android.view.Display.FLAG_PRIVATE != 0) add("비공개")
                    if (f and android.view.Display.FLAG_SECURE != 0) add("보안")
                    if (f and android.view.Display.FLAG_PRESENTATION != 0) add("프레젠테이션")
                }.joinToString(",").ifEmpty { "일반" }
                val m = android.util.DisplayMetrics().also { @Suppress("DEPRECATION") d.getRealMetrics(it) }
                Bus.log("   화면 #${d.displayId} '${d.name}' ${m.widthPixels}×${m.heightPixels} [$tags]")
            }
        } catch (e: Exception) { Bus.log("   화면 목록을 읽지 못했습니다: ${e.message}") }
        Bus.log("   접근성: ${if (BossA11yService.instance != null) "켜짐" else "꺼짐"} · " +
                "게임: ${Bus.gameLabel ?: "못 찾음"} (화면 #${Bus.gameDisplay}) · " +
                "보스 사진 표시: 화면 #${Bus.overlayDisplay} · 저장된 게임 앱: ${Prefs.gamePackage(this) ?: "없음"}")
        BossA11yService.instance?.findGame()
    }
    private var addBtn: Button? = null
    private var addWhereBtn: Button? = null
    private var sourceBtn: Button? = null

    private val changeListener: () -> Unit = { refresh() }

    // ── 권한 / 선택 런처 ─────────────────────────────────────────

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            // 실제로 감시가 시작됐는지는 서비스가 정한다.
            // (예전에는 여기서 먼저 '감시 중' 으로 바꿔서, 시작이 실패하면 [멈춤] 버튼만 남고
            //  눌러도 아무 반응이 없는 '먹통' 상태가 됐다 — 뮤뮤플레이어에서 동의 창이 사라질 때 등)
            CaptureService.start(
                this, res.resultCode, res.data!!, mode,
                Prefs.downscale(this), Prefs.intervalMs(this)
            )
            refresh()
            // 시작하면 바로 게임으로 넘어갈 수 있게 홈으로 내린다
            Toast.makeText(this, "감시를 시작했습니다. 게임을 켜세요", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        } else {
            toast("화면 캡처를 허용하지 않으면 보스를 인식할 수 없습니다.")
        }
    }

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 거부해도 동작은 한다 — 알림만 안 보인다 */ }

    /** 백업(사진첩 › 운빨보스알림)에서 내 사진 되살리기 — 여러 장을 한꺼번에 고른다, 폴더를 바로 연다 */
    private val pickBackup = registerForActivityResult(
        object : ActivityResultContracts.OpenMultipleDocuments() {
            override fun createIntent(context: android.content.Context, input: Array<String>): Intent =
                super.createIntent(context, input).apply {
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, Backup.FOLDER_URI)
                }
        }
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        val (ok, skipped) = templates.importAll(uris)
        val sets = templates.lastSettingsRestored
        Bus.log("📦 백업에서 내 사진 $ok 장" + (if (sets >= 0) "과 설정" else "") + "을 되살렸습니다." +
                if (skipped.isNotEmpty()) " (건너뜀: ${skipped.size}개)" else "")
        toast("내 사진 $ok 장" + (if (sets >= 0) " · 설정" else "") + " 되살림")
        if (sets >= 0) Bus.settingsChanged()
        // 다시 깐 앱은 예전 설치가 남긴 백업을 자기 것으로 보지 않으므로, 이번 설치 기준으로 다시 백업해 둔다
        val app = applicationContext
        Thread {
            try { Backup.saveAll(app) } catch (_: Throwable) {}
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                // 설정을 되살렸으면 화면의 체크·막대가 새 값으로 보이게 다시 그린다
                if (sets >= 0) recreate() else { refresh(); updateBackupStatus(force = true) }
            }
        }.start()
    }

    /** 백업 상태 글자 (사진첩 › 운빨보스알림 기준) */
    private var backupStatusView: TextView? = null
    private var backupStatusAt = 0L

    private fun updateBackupStatus(force: Boolean = false) {
        val v = backupStatusView ?: return
        val now = System.currentTimeMillis()
        if (!force && now - backupStatusAt < 3000) return
        backupStatusAt = now
        val app = applicationContext
        Thread {
            val st = try { Backup.status(app) } catch (_: Throwable) { null } ?: return@Thread
            runOnUiThread {
                if (st.tplTotal == 0) {
                    v.text = "ⓘ 아직 백업할 내 사진이 없습니다." + if (st.settingsSaved) " (설정은 백업됨)" else ""
                    v.setTextColor(DIM)
                } else if (st.allOk) {
                    v.text = "✅ 백업 완료 — 내 사진 ${st.tplTotal}장 · 설정"
                    v.setTextColor(Color.parseColor("#FF2ECC71"))
                } else {
                    val miss = ArrayList<String>()
                    if (st.tplMissing > 0) miss.add("내 사진 ${st.tplMissing}장")
                    if (!st.settingsSaved) miss.add("설정")
                    v.text = "⚠️ 아직 백업 안 됨: ${miss.joinToString(" · ")}\n→ [📦 지금 백업] 을 눌러 주세요"
                    v.setTextColor(Color.parseColor("#FFF1C40F"))
                }
            }
        }.start()
    }

    /** [백업에서 되살리기] 안내 → 폴더에서 여러 장 고르기 */
    private fun askRestore() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("백업에서 되살리기")
            .setMessage("'${Backup.LOCATION}' 폴더가 열립니다.\n\n" +
                    "1) 사진 한 장을 꾹 눌러 선택합니다.\n" +
                    "2) 위쪽의 '모두 선택'(또는 ⋮ › 모두 선택)을 누릅니다.\n" +
                    "   (몇 장만 되살리려면 원하는 사진을 하나씩 톡톡 누르면 됩니다)\n" +
                    "3) '선택' 또는 '열기' 를 누르면 끝!\n\n" +
                    "내 사진과 설정('설정백업')이 함께 돌아옵니다. 자르기 전 전체 화면('캡처_날짜' 사진)은 알아서 건너뜁니다.\n" +
                    "폴더가 바로 안 열리면 ☰ › 사진(Pictures) › 운빨보스알림 으로 들어가 주세요.")
            .setPositiveButton("사진 고르기") { _, _ -> pickBackup.launch(arrayOf("image/png")) }
            .setNegativeButton("취소", null)
            .show()
    }

    private val pickTemplates = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        val (ok, skipped) = templates.importAll(uris)
        Bus.log("🖼 인식용 사진 $ok 장을 등록했습니다." +
                if (skipped.isNotEmpty()) " (PNG가 아니어서 건너뜀: ${skipped.size}개)" else "")
        refresh()
    }

    /** 폰 스크린샷을 골라 보스만 잘라내기 (파일에서) */
    private val pickScreenshot = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) openCrop(uri) }

    /** 사진첩(카메라 사진·스크린샷)에서 골라 보스만 잘라내기 — 기본 */
    private val pickFromGallery = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) openCrop(uri) }

    /**
     * 고른 사진을 여기서 읽어서 자르기 화면에 넘긴다.
     * (사진첩에서 받은 읽기 권한은 이 화면에만 있어서, 주소만 넘기면 자르기 화면이 못 읽는 기기가 있다)
     */
    private fun openCrop(uri: Uri) {
        val bmp = try {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
            var sample = 1
            // 아주 큰 카메라 사진은 줄여서 읽는다 (메모리 부족 방지) — 스크린샷은 그대로
            while (o.outWidth / sample > 4000 || o.outHeight / sample > 4000) sample *= 2
            contentResolver.openInputStream(uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            }
        } catch (_: Throwable) { null }
        if (bmp == null) { toast("사진을 읽지 못했습니다"); return }
        CropActivity.pendingBitmap = bmp
        startActivity(Intent(this, CropActivity::class.java)
            .putExtra(CropActivity.EXTRA_FROM_MEMORY, true)
            .putExtra(CropActivity.EXTRA_MODE, mode.key))
    }

    /**
     * [사진 추가] — 기본은 사진첩에서 스크린샷을 골라 보스만 잘라 넣는다.
     * '파일' 로 바꾸면 이미 잘라 둔 PNG 파일들을 이름 그대로 한꺼번에 가져온다.
     */
    private fun addPictures() {
        if (Prefs.pickFromGallery(this)) {
            try {
                pickFromGallery.launch(androidx.activity.result.PickVisualMediaRequest(
                    ActivityResultContracts.PickVisualMedia.ImageOnly))
            } catch (_: Exception) {
                pickScreenshot.launch(arrayOf("image/*"))
            }
        } else {
            pickTemplates.launch(arrayOf("image/png"))
        }
    }

    private val pickVoices = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        var n = 0
        val dir = java.io.File(filesDir, "voices").apply { mkdirs() }
        for (u in uris) {
            try {
                val name = queryName(u) ?: continue
                if (!name.lowercase().endsWith(".mp3")) continue
                contentResolver.openInputStream(u)?.use { ins ->
                    java.io.File(dir, name).outputStream().use { o -> ins.copyTo(o) }
                }
                n++
            } catch (_: Exception) {
            }
        }
        Bus.log("🔊 음성 파일 $n 개를 등록했습니다.")
        refresh()
    }

    private val pickSeqJson = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val store = seqRepo.load()
        val n = seqRepo.importFrom(uri, store)
        Bus.log(if (n > 0) "🗂 기록 ${n}판을 가져왔습니다. (누적 ${store.games.size}판)"
                else "🗂 새로 가져올 판이 없습니다. (이미 있는 기록이거나 형식이 다릅니다)")
        refresh()
    }

    private var statsInfoView: TextView? = null

    // ── 화면 ─────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val installed = AssetInstaller.installIfNeeded(this)
        templates = TemplateStore(this)
        seqRepo = SeqRepo(this)
        speaker = Speaker(this)
        // 설정이 바뀌면 잠시 뒤 사진첩 › 운빨보스알림 '설정백업' 에 자동으로 남긴다 (v4.6)
        Backup.watchSettings(this)
        mode = GameMode.from(Prefs.mode(this))

        if (!OpenCVLoader.initLocal()) {
            toast("OpenCV를 불러오지 못했습니다. 앱을 다시 설치해 주세요.")
        }

        val root = buildUi()
        setContentView(root)
        UiInsets.apply(root)

        if (installed > 0) {
            Bus.log("📦 기본 자료 ${installed}개를 준비했습니다. (보스 사진 · 인식용 사진 · 음성)")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        Bus.onLog = { appendLog(it) }
        Bus.onExit = { finishAndRemoveTask() }
        Bus.addChangeListener(changeListener)
        Bus.recordedGames = seqRepo.load().games.size
        refresh()

        // 처음 켤 때 한 번 — PC 사진을 그대로 쓸지, 폰에서 새로 등록할지 묻는다
        if (!Prefs.templateSourceAsked(this)) askTemplateSource()

    }

    /** 깃허브 릴리스에서 새 버전을 찾아 있으면 안내 창을 띄운다 */
    // v3.3: 앱이 오래 켜져 있어도(감시 서비스 때문에 프로세스가 안 죽는다) 화면으로 돌아올 때마다 확인한다.
    //       너무 자주 묻지 않게 자동 확인은 10분에 한 번, [새 버전 확인] 버튼은 바로 확인한다.
    private fun checkForUpdate(manual: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!manual && now - lastUpdateCheckAt < 10 * 60_000L) return
        lastUpdateCheckAt = now
        UpdateChecker.check(this) { info ->
            if (isFinishing || isDestroyed) return@check
            if (info == null) {
                if (manual) toast("지금 최신 버전(v${versionName()})이거나, 인터넷에 연결되지 않아 확인하지 못했습니다")
                return@check
            }
            if (!manual && Prefs.skippedUpdate(this) == info.tag) return@check
            val link = info.apkUrl ?: info.pageUrl
            android.app.AlertDialog.Builder(this)
                .setTitle("새 버전 ${info.tag} 이 나왔습니다")
                .setMessage("지금 버전: v${versionName()}\n\n" +
                        "[받기] 를 누르면 인터넷 창에서 이 기기에 맞는 앱(${UpdateChecker.variant()})이 내려받아집니다. " +
                        "다 받으면 알림창이나 '다운로드' 폴더에서 파일을 눌러 설치해 주세요.")
                .setPositiveButton("받기") { _, _ ->
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link)))
                    } catch (_: Exception) {
                        toast("인터넷 창을 열지 못했습니다")
                    }
                }
                .setNegativeButton("나중에", null)
                .setNeutralButton("이 버전은 건너뛰기") { _, _ -> Prefs.setSkippedUpdate(this, info.tag) }
                .show()
        }
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) { "" }

    /**
     * 인식용 사진을 어떻게 쓸지 고른다.
     *   • PC 사진 그대로: 앱에 넣어 둔 PC 캡처를 쓴다. 바로 쓸 수 있지만 폰 화면과 달라 덜 맞을 수 있다.
     *   • 폰에서 새로 등록: 내가 폰에서 캡처한 사진만 쓴다. 처음에 등록하는 수고가 있지만 인식이 가장 정확하다.
     */
    private fun askTemplateSource() {
        val usingDefault = Prefs.usePcTemplates(this)
        val mine = Prefs.userTemplates(this).size
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("인식용 보스 사진을 어떻게 할까요?")
            .setMessage(
                "어느 쪽을 골라도 처음에는 앱에 들어 있는 기본 사진으로 바로 인식합니다. " +
                "그러다 보스마다 내가 직접 캡처해 등록하면, 그 보스만 내 사진으로 바뀝니다. " +
                "기본 사진으로 잘 인식되는 보스는 굳이 등록하지 않아도 됩니다.\n\n" +
                "• 기본 사진 그대로 (추천): 모든 사진을 같은 기준(보통 60%)으로 비교합니다.\n\n" +
                "• 직접 새로 등록: 내가 찍은 사진과 이 기기용 사진은 더 엄격한 기준(72%)으로 비교해서 엉뚱한 곳에 덜 걸립니다. " +
                "앱 기본(PC) 사진을 쓰는 보스는 보통 기준을 씁니다. 지금 등록된 내 사진: ${mine}장\n\n" +
                "언제든 메인 화면 '인식용 사진' 에서 바꿀 수 있습니다." +
                if (Prefs.templateSourceAsked(this)) "\n\n(지금: ${if (usingDefault) "기본 사진 그대로" else "직접 새로 등록"})" else ""
            )
            .setPositiveButton("기본 사진 그대로") { _, _ ->
                Prefs.setUsePcTemplates(this, true)
                Bus.log("🧩 [인식용 사진] 기본 사진으로 인식합니다. (직접 캡처한 사진도 함께 씁니다)")
                refresh()
            }
            .setNegativeButton("직접 새로 등록") { _, _ ->
                Prefs.setUsePcTemplates(this, false)
                Bus.log("🆕 [인식용 사진] 내가 등록한 사진은 엄격한 기준으로 씁니다. 등록 안 한 보스는 기본 사진으로 인식합니다.")
                refresh()
                if (Prefs.userTemplates(this).isEmpty()) showRegisterGuide()
            }
            .setCancelable(Prefs.templateSourceAsked(this))
            .show()
    }

    /** 새로 등록할 때 순서 안내 */
    private fun showRegisterGuide() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("보스 사진 등록하는 법")
            .setMessage(
                "1. [시작] 을 누르고 게임을 켭니다.\n" +
                "2. 보스가 나오면 게임 위 [보스설정 → 보스캡처] 를 누릅니다.\n" +
                "3. 두 손가락으로 확대해서 주황 네모로 보스만 감싸고, 보스 이름을 고른 뒤 [저장].\n" +
                "4. 로비 화면(태초로비 · 침공로비)과 '다시하기' 화면(공통로비 1·2·3)도 같은 방법으로 등록하면 " +
                "판이 끝날 때 보스 사진이 자동으로 초기화됩니다.\n\n" +
                "태초와 침공은 보스 그림이 조금 달라서 각각 등록해야 합니다. " +
                "등록 현황은 '저장된 보스 사진 보기' 맨 위에 나옵니다."
            )
            .setPositiveButton("알겠어요", null)
            .show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val outer = ScrollView(this).apply { setBackgroundColor(BG) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        // 태블릿처럼 넓은 화면에서는 내용 폭을 제한하고 가운데에 둔다
        val frame = FrameLayout(this)
        frame.addView(col, FrameLayout.LayoutParams(
            UiInsets.contentWidth(this), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        outer.addView(frame)

        // ── 제목 (갑자 캐릭터 + 이름) ──
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.gapja_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(64), dp(64)).also { it.rightMargin = dp(12) })
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBox.addView(TextView(this).apply {
            text = "운빨보스알림"
            setTextColor(ACCENT); textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        })
        titleBox.addView(body("운빨존많겜 보스 알림 · 폰판 v${versionName()}"))
        header.addView(titleBox)
        col.addView(header)
        col.addView(btn("🔄 새 버전 확인", "#2C3E50") { checkForUpdate(manual = true) })

        // ── 상태 ──
        statusView = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(CARD)
            setLineSpacing(0f, 1.25f)
        }
        col.addView(statusView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).also { it.setMargins(0, dp(12), 0, 0) })

        // ── 시작 ──
        startBtn = Button(this).apply {
            text = "시작"
            textSize = 24f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            isAllCaps = false
            setOnClickListener {
                if (Bus.running && CaptureService.isAlive()) {
                    CaptureService.send(this@MainActivity, CaptureService.ACTION_STOP)
                } else {
                    // 서비스가 없는데 '감시 중' 으로 남아 있으면 바로잡고 다시 시작한다
                    Bus.running = false
                    startCapture()
                }
            }
        }
        col.addView(startBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(72)).also { it.setMargins(0, dp(12), 0, 0) })
        // v5.8: 일시정지 · 재개 — 화면 공유는 그대로 두고 보스 인식만 잠깐 멈춘다 (감시 중에만 보인다)
        pauseBtn = btn("", "#7F8C8D") { togglePause() }.also { it.visibility = View.GONE }
        col.addView(pauseBtn!!)
        col.addView(row(
            btn("↩️ 되돌리기", "#7F8C8D") { CaptureService.send(this, CaptureService.ACTION_UNDO) },
            btn("🔄 판 종료", "#2980B9") {
                CaptureService.send(this, CaptureService.ACTION_RESET)
                toast("이번 판을 끝내고 초기화했습니다 (침공 판은 기록됩니다)")
            }
        ))

        // ── 처음 준비: 권한 2가지 ──
        col.addView(h("처음 준비 — 권한 2가지"))
        permView = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(CARD)
            setLineSpacing(0f, 1.3f)
        }
        col.addView(permView)
        col.addView(row(
            btn("① 다른 앱 위에 표시", "#8E44AD") {
                if (OverlayService.canDraw(this)) toast("이미 켜져 있습니다")
                else startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            },
            btn("② 접근성", "#8E44AD") { showA11yGuide() }
        ))
        col.addView(guideLink("접근성이 회색이라 안 눌리면 → 📖 해결 방법", "trouble"))
        col.addView(btn("🔋 접근성이 자꾸 꺼질 때 — 배터리 절전에서 빼기", "#2A3644") { openBatterySettings() })

        // ── 인식 방식: 화면 공유 / 접근성 ──
        col.addView(h("인식 방식"))
        methodView = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(CARD)
            setLineSpacing(0f, 1.3f)
        }
        col.addView(methodView)
        projBtn = btn("📺 화면 공유", "#3C4B5A") {
            Prefs.setUseA11y(this, false); refresh()
            Bus.log("📺 [인식 방식] 화면 공유 — 빠르지만 시작할 때 확인창이 뜹니다.")
        }
        a11yBtn = btn("♿ 접근성 (확인창 없음)", "#3C4B5A") {
            if (!BossA11yService.supported()) { toast("안드로이드 11 이상에서만 쓸 수 있습니다"); return@btn }
            Prefs.setUseA11y(this, true); refresh()
            Bus.log("♿ [인식 방식] 접근성 — 확인창 없이 시작합니다.")
            if (!BossA11yService.isOn(this)) showA11yGuide()
        }
        col.addView(row(projBtn!!, a11yBtn!!))
        a11yOnBtn = btn("⚙️ 접근성 켜러 가기", "#8E44AD") { showA11yGuide() }
        col.addView(a11yOnBtn)
        findGameBtn = btn("🔍 게임 화면 다시 찾기", "#2A3644") {
            BossA11yService.forgetGame(this)
            toast("게임(운빨존많겜)을 켜 두면 자동으로 다시 찾습니다")
            refresh()
        }
        col.addView(findGameBtn)
        col.addView(btn("🖥 화면 진단 (안 보일 때 로그로 확인)", "#2A3644") { diagnoseDisplays() }.also { diagBtn = it })

        // ── 사진 등록: 캡처함 · 저장된 보스 사진 (모드·배속 위) ──
        col.addView(h("사진 등록 (캡처함 · 저장된 보스 사진)"))
        col.addView(body("게임 위 [보스설정 → 보스캡처] 로 등록합니다."))
        snapsBtn = btn("", "#16A085") { startActivity(Intent(this, SnapsActivity::class.java)) }
        col.addView(snapsBtn)
        col.addView(btn("🖼 저장된 보스 사진 · 로비 화면 보기", "#2980B9") {
            startActivity(Intent(this, GalleryActivity::class.java))
        })
        col.addView(check("캡처하면 바로 자르기 화면 열기  (끄면 캡처함에 저장만)",
            Prefs.cropRightAway(this)) { Prefs.setCropRightAway(this, it) })

        // ── 모드 · 배속 (PC판처럼 버튼 하나씩) ──
        col.addView(h("모드 · 배속"))
        modeBtn = btn("", "#8E44AD") {
            mode = if (mode == GameMode.INVASION) GameMode.NORMAL else GameMode.INVASION
            Prefs.setMode(this, mode.key)
            CaptureService.send(this, CaptureService.ACTION_MODE, mode)
            refresh()
        }
        col.addView(modeBtn)
        col.addView(body("로비 화면이 보이면 태초 ⇄ 침공이 자동으로 바뀝니다."))
        val speedBtn = btn("", "#16A085") {}
        speedLockBtn = speedBtn
        speedBtn.setOnClickListener {
            Prefs.setSpeedLock(this, !Prefs.speedLock(this)); syncSpeedBtn()
            Bus.log(if (Prefs.speedLock(this))
                "🔒 [배속 고정] 태초는 2배속, 침공은 앞 ${PcDefaults.INVASION_EARLY_2X_PCT}% 만 2배속으로 계산합니다."
                else "🔓 [배속 자동 인식] 게임의 ▶x2 버튼 색(초록 = 2배속, 회색 = 1배속)을 읽어서 계산합니다.")
            Bus.settingsChanged()
        }
        syncSpeedBtn()
        col.addView(speedBtn)
        col.addView(body("누르면 고정 ⇄ 자동. 자동은 ▶x2 버튼 색을 읽습니다 (초록 = 2배속 · 회색 = 1배속)."))

        // ── 보스 사진 표시 ──
        col.addView(h("보스 사진 표시"))
        col.addView(check("보스 사진 전체 표시  (끄면 음성만)", Prefs.overlayShowAll(this)) {
            Prefs.setOverlayShowAll(this, it); Bus.settingsChanged()
        })
        // v5.8: 보스 사진 스타일 — 회전(가운데 큰 원) / v6.0 겹침(같은 크기로 겹침) / 기존(사진 줄)
        col.addView(body("사진 스타일"))
        styleWheelBtn = btn("🎯 회전", "#3C4B5A") { setStyle(Prefs.STYLE_WHEEL) }
        styleStackBtn = btn("🧱 겹침", "#3C4B5A") { setStyle(Prefs.STYLE_STACK) }
        styleStripBtn = btn("📏 기존 (줄)", "#3C4B5A") { setStyle(Prefs.STYLE_STRIP) }
        col.addView(row(styleWheelBtn!!, styleStackBtn!!, styleStripBtn!!))
        // 회전 · 겹침 스타일 설정 — 가운데 원 위·아래로 보이는 칸 수
        val wBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wheelBox = wBox
        wBox.addView(body("위·아래 칸 수"))
        wheelSlotBtns.clear()
        val slotViews = ArrayList<View>()
        for (n in 4..6) {
            val b = btn("${n}칸", "#3C4B5A") {
                Prefs.setWheelSlots(this, n); syncStyleBtns(); Bus.settingsChanged()
            }
            wheelSlotBtns.add(n to b); slotViews.add(b)
        }
        wBox.addView(row(*slotViews.toTypedArray()))
        col.addView(wBox)
        // 기존 스타일 설정 — 사진 줄
        val sBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stripBox = sBox
        sBox.addView(check("침공 특수보스 사진 표시", Prefs.showSpecial(this)) {
            Prefs.setShowSpecial(this, it); Bus.settingsChanged()
        })
        sBox.addView(check("자동 축소", Prefs.autoShrink(this)) {
            Prefs.setAutoShrink(this, it); Bus.settingsChanged()
        })
        sBox.addView(check("사진 터치 통과  (켜면 사진 위도 게임이 눌림)",
            Prefs.stripPassThrough(this)) {
            Prefs.setStripPassThrough(this, it); Bus.settingsChanged()
        })
        val hBtn = btn("가로", "#3C4B5A") {}
        val vBtn = btn("세로", "#3C4B5A") {}
        fun syncLayout() {
            val v = Prefs.overlayVertical(this)
            vBtn.setBackgroundColor(Color.parseColor(if (v) "#1ABC9C" else "#3C4B5A"))
            hBtn.setBackgroundColor(Color.parseColor(if (!v) "#1ABC9C" else "#3C4B5A"))
        }
        hBtn.setOnClickListener {
            Prefs.setOverlayVertical(this, false); Prefs.setOverlayLengthDp(this, 0)
            syncLayout(); Bus.settingsChanged()
        }
        vBtn.setOnClickListener {
            Prefs.setOverlayVertical(this, true); Prefs.setOverlayLengthDp(this, 0)
            syncLayout(); Bus.settingsChanged()
        }
        syncLayout()
        sBox.addView(body("사진 배치"))
        sBox.addView(row(hBtn, vBtn))
        sBox.addView(slider("사진 최대 크기", 20, 160, Prefs.overlayMaxDp(this), "dp") {
            Prefs.setOverlayMaxDp(this, it); Bus.settingsChanged()
        })
        col.addView(sBox)
        syncStyleBtns()
        col.addView(body("자리 · 크기는 게임 위 [보스설정 → 위치조절]"))
        col.addView(btn("🔓 다른 앱 위에 표시 권한 허용", "#8E44AD") {
            if (OverlayService.canDraw(this)) toast("이미 허용되어 있습니다")
            else startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")))
        })

        // ── v5.8: 게임 위 [보스설정] 메뉴에 보일 버튼 ──
        col.addView(h("게임 위 [보스설정] 메뉴 버튼"))
        col.addView(body("체크한 버튼만 메뉴에 나옵니다. 위치조절 · 홈앱이동 · 종료는 항상 있습니다."))
        val menuItems = listOf(
            "pause" to "일시정지 · 재개",
            "capture" to "보스캡처",
            "zone" to "인식위치",
            "reset" to "보스리셋",
            "misfire" to "오인식",
            "mode" to "태초 ⇄ 침공",
            "speed" to "2배속고정 ⇄ 자동배속",
            "voice" to "음성만 ⇄ 사진표시",
            "snaps" to "캡처함",
            "gallery" to "저장보스"
        ).filter { it.first in Prefs.MENU_KEYS }
        var i = 0
        while (i < menuItems.size) {
            val pair = menuItems.subList(i, kotlin.math.min(i + 2, menuItems.size)).map { (key, label) ->
                check(label, Prefs.menuBtnOn(this, key)) { Prefs.setMenuBtnOn(this, key, it); Bus.settingsChanged() }
                    .also { it.textSize = 12f }
            }
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                for (v in pair) addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (pair.size == 1) addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 1, 1f))
            })
            i += 2
        }

        // ── 발열 줄이기 ──
        col.addView(h("발열 줄이기"))
        col.addView(check("발열 줄이기 (절전) — 켜 두는 것을 권장", Prefs.powerSave(this)) { Prefs.setPowerSave(this, it) })

        // ── 음성 ──
        col.addView(h("음성"))
        col.addView(check("보스 인식 음성", Prefs.voiceEnabled(this)) { Prefs.setVoiceEnabled(this, it) })
        // 보스볼륨 (v3.8) — 보스 알림 음성 크기. 막대에서 손을 떼면 샘플 음성이 나온다
        col.addView(slider("보스볼륨", 0, 100, Prefs.bossVolume(this), "%") {
            Prefs.setBossVolume(this, it)
            speaker.say("보스 알림 음량입니다")
        })
        col.addView(row(
            btn("🔈 음성 테스트", "#16A085") { speaker.sayBoss("그런트") },
            btn("🔊 MP3 추가", "#2980B9") { pickVoices.launch(arrayOf("audio/mpeg")) }
        ))
        col.addView(btn("🎵 보스별 음성 · 멘트 바꾸기 (인식 · 경보 · 멘트 · 80R 멘트)", "#8E44AD") {
            startActivity(Intent(this, VoiceActivity::class.java))
        })
        // v5.3: 능력치 알림 (방깍 · 공증 · 공속 · 마법회복)
        col.addView(btn("📊 능력치 알림 설정 (방깍 · 공증 · 공속 · 마법회복 · 공증 터짐)", "#D35400") {
            startActivity(Intent(this, StatActivity::class.java))
        })
        col.addView(guideLink("MP3 파일 이름 규칙 → 📖 설명서", "voice"))

        // ── 보스 위험 경보 ──
        buildWarnings(col)

        // ── 인식용 사진: PC 사진 / 새로 등록 ──
        col.addView(h("인식용 사진"))
        sourceView = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(CARD)
            setLineSpacing(0f, 1.3f)
        }
        col.addView(sourceView)
        sourceBtn = btn("", "#8E44AD") { askTemplateSource() }
        col.addView(sourceBtn)
        col.addView(row(
            btn("📦 지금 백업", "#2C3E50") {
                val n = Backup.saveAll(this)
                toast(if (n > 0) "내 사진 ${n}장과 설정을 '${Backup.LOCATION}' 에 백업했습니다"
                      else "설정을 '${Backup.LOCATION}' 에 백업했습니다 (백업할 내 사진은 아직 없습니다)")
                updateBackupStatus(force = true)
            },
            btn("♻️ 백업에서 되살리기", "#2C3E50") { askRestore() }
        ))
        backupStatusView = TextView(this).apply {
            setTextColor(DIM); textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        col.addView(backupStatusView)

        // ── 기본 자료 ──
        col.addView(h("기본 자료"))
        resView = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(CARD)
            setLineSpacing(0f, 1.3f)
        }
        col.addView(resView)
        addBtn = btn("", "#34495E") { addPictures() }
        col.addView(addBtn)
        addWhereBtn = btn("", "#2A3644") {
            Prefs.setPickFromGallery(this, !Prefs.pickFromGallery(this)); refresh()
            toast(if (Prefs.pickFromGallery(this)) "사진첩에서 고르도록 바꿨습니다" else "파일에서 PNG를 고르도록 바꿨습니다")
        }
        col.addView(addWhereBtn)

        // ── 로그 ──
        col.addView(h("로그"))
        logScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#FF0E1A24"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        logView = TextView(this).apply {
            setTextColor(Color.parseColor("#FFD5DEE6")); textSize = 11f
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.2f)
        }
        logScroll.addView(logView)
        col.addView(logScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(200)))
        col.addView(btn("로그 지우기", "#7F8C8D") { Bus.clearLogs(); logView.text = "" })

        // ── 고급 설정 (접힘) ──
        val adv = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        col.addView(btn("⚙️ 고급 설정 펼치기 / 접기", "#2A3644") {
            adv.visibility = if (adv.visibility == View.GONE) View.VISIBLE else View.GONE
        }.also { (it.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(16) })
        col.addView(adv)
        buildAdvanced(adv)

        // ── 자세한 사용설명서 (v5.6) — 설명은 모두 여기에 ──
        col.addView(Button(this).apply {
            text = "📖 자세한 사용설명서"
            textSize = 17f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            isAllCaps = false
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#FF1F618D"))
                setStroke(dp(1), Color.parseColor("#FF5DADE2"))
            }
            setOnClickListener { startActivity(Intent(this@MainActivity, ManualActivity::class.java)) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56)).also { it.setMargins(0, dp(20), 0, dp(4)) })

        return outer
    }

    /**
     * 보스 위험 경보 목표 시간 — PC판 설정 화면과 같은 구성.
     * 보스가 인식되고 이 시간(게임 안 시간)이 지나면 경보음(또는 경보 멘트)이 울린다.
     */
    private fun buildWarnings(col: LinearLayout) {
        col.addView(h("보스 위험 경보 목표 시간 (기준 초)"))
        col.addView(check("위험 경보 사용", Prefs.warningEnabled(this)) { Prefs.setWarningEnabled(this, it) })

        val fields = ArrayList<Pair<EditText, () -> Int>>()
        fun numField(initial: Int, onSet: (Int) -> Unit): EditText = EditText(this).apply {
            setText(initial.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.BLACK); textSize = 14f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.WHITE)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable?) {
                    e?.toString()?.trim()?.toIntOrNull()?.let(onSet)
                }
            })
        }
        fun pair(label: String, color: Int, et: EditText) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, dp(3))
            addView(TextView(this@MainActivity).apply {
                text = label; setTextColor(color); textSize = 13f
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(et, LinearLayout.LayoutParams(dp(72), dp(36)))
            // 입력칸 옆에 작은 글씨로 분·초 — 숫자를 바꾸면 자동으로 따라 바뀐다
            val hint = TextView(this@MainActivity).apply {
                setTextColor(Color.parseColor("#FF95A5A6")); textSize = 11f
                setSingleLine(true)
                setPadding(dp(6), 0, 0, 0)
                text = secToMinSec(et.text?.toString())
            }
            et.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable?) { hint.text = secToMinSec(e?.toString()) }
            })
            addView(hint, LinearLayout.LayoutParams(dp(76), LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        val green = Color.parseColor("#FF2ECC71"); val red = Color.parseColor("#FFE74C3C")
        val white = Color.WHITE; val special = Color.parseColor("#FFE74C3C")

        val baseN = numField(Prefs.warnBase(this, GameMode.NORMAL)) { Prefs.setWarnBase(this, GameMode.NORMAL, it) }
        val baseI = numField(Prefs.warnBase(this, GameMode.INVASION)) { Prefs.setWarnBase(this, GameMode.INVASION, it) }
        fields.add(baseN to { Prefs.warnBase(this, GameMode.NORMAL) })
        fields.add(baseI to { Prefs.warnBase(this, GameMode.INVASION) })
        col.addView(pair("🟢 일반(태초) 모드", green, baseN))
        col.addView(pair("🔥 침공 모드", red, baseI))

        col.addView(TextView(this).apply {
            text = "특수 보스 개별 경보 타이머 (초)"
            setTextColor(Color.parseColor("#FF3498DB")); textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(10), 0, dp(2))
        })
        for ((m, list, title, tc) in listOf(
            Quad(GameMode.NORMAL, PcDefaults.WARN_SPECIAL_NORMAL_LIST, "🟢 일반(태초) 모드", green),
            Quad(GameMode.INVASION, PcDefaults.WARN_SPECIAL_INVASION_LIST, "🔥 침공 모드", red)
        )) {
            col.addView(TextView(this).apply {
                text = title; setTextColor(tc); textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(6), 0, 0)
            })
            for (b in list) {
                val et = numField(Prefs.warnSpecial(this, m, b) ?: Prefs.warnBase(this, m)) {
                    Prefs.setWarnSpecial(this, m, b, it)
                }
                fields.add(et to { Prefs.warnSpecial(this, m, b) ?: Prefs.warnBase(this, m) })
                col.addView(pair(b, if (BossCatalog.isSpecial(b)) special else white, et))
            }
        }
        col.addView(btn("↺ 기본값으로 되돌리기", "#7F8C8D") {
            Prefs.resetWarnings(this)
            for ((et, get) in fields) et.setText(get().toString())
            toast("위험 경보 시간을 기본값으로 되돌렸습니다")
        })
    }

    /** 초를 "(1분57초)" 꼴로. 59초 이하는 "(57초)", 딱 떨어지면 "(2분)". 숫자가 아니면 빈 글자 */
    private fun secToMinSec(text: String?): String {
        val sec = text?.trim()?.toIntOrNull() ?: return ""
        if (sec < 0) return ""
        val m = sec / 60; val r = sec % 60
        return when {
            m == 0 -> "(${r}초)"
            r == 0 -> "(${m}분)"
            else -> "(${m}분${r}초)"
        }
    }

    private data class Quad(val a: GameMode, val b: List<String>, val c: String, val d: Int)

    /** 고급 설정 — 기존 기능을 그대로 두되 평소엔 접어 둔다 */
    private fun buildAdvanced(col: LinearLayout) {
        col.addView(h("성능"))
        col.addView(body("버벅이면 화면 축소율을 낮추고 검사 간격을 늘리세요. (다음 '시작'부터 적용)"))
        col.addView(slider("화면 축소", 25, 100, (Prefs.downscale(this) * 100).toInt(), "%") {
            Prefs.setDownscale(this, it)
        })
        col.addView(slider("검사 간격", 50, 1000, Prefs.intervalMs(this).toInt(), "ms") {
            Prefs.setIntervalMs(this, it)
        })
        col.addView(check("보스 이름 읽기", Prefs.speakBossName(this)) { Prefs.setSpeakBossName(this, it) })
        col.addView(slider("읽기 속도 (내장 TTS)", 50, 200, (Prefs.speechRate(this) * 100).toInt(), "%") {
            Prefs.setSpeechRate(this, it)
        })

        col.addView(h("네임텍 가려짐 구제"))
        col.addView(slider("조각 동의 수 (0=끔)", 0,
            BossCatalog.TILE_ROWS * BossCatalog.TILE_COLS, Prefs.tileMinAgree(this), "/16") {
            Prefs.setTileMinAgree(this, it)
        })
        col.addView(slider("조각 평균 점수", 50, 99, (Prefs.tileMinScore(this) * 100).toInt(), "%") {
            Prefs.setTileMinScore(this, it)
        })

        col.addView(h("80R 안내"))
        col.addView(slider("확정 후 안내 지연", 0, 10000, Prefs.announceDelayMs(this).toInt(), "ms") {
            Prefs.setAnnounceDelayMs(this, it)
        })

        col.addView(h("남은 보스 4마리 예측 (침공)"))
        col.addView(guideLink("80R 안내가 어떻게 나오나요? → 📖 설명서", "r80"))
        col.addView(check("남은 보스 4마리 화면·음성 안내", Prefs.remainEnabled(this)) {
            Prefs.setRemainEnabled(this, it)
        })
        col.addView(check("태초 80R 확정 화면·음성 안내", Prefs.normal80Enabled(this)) {
            Prefs.setNormal80Enabled(this, it)
        })
        col.addView(slider("70R 보스 인식 후 안내까지", 0, 30, Prefs.remainDelaySec(this), "초") {
            Prefs.setRemainDelaySec(this, it)
        })
        col.addView(slider("예측 화면 표시 시간 (0 = 80R 보스가 나올 때까지 계속)", 0, 60,
            Prefs.remainShowSec(this), "초") {
            Prefs.setRemainShowSec(this, it)
        })

        col.addView(h("화면 공유 확인창 없애기 (뮤뮤플레이어 · 루팅 기기)"))
        col.addView(body("루트 권한이 있는 기기(뮤뮤 등)만 · 안드로이드 13 이하"))
        col.addView(row(
            btn("🔓 확인창 없애기 (루트)", "#8E44AD") { setProjectionAppOp(true) },
            btn("↺ 되돌리기", "#7F8C8D") { setProjectionAppOp(false) }
        ))

        col.addView(h("인식용 사진 파일"))
        col.addView(row(
            btn("🖼 PNG 파일 추가", "#2980B9") { pickTemplates.launch(arrayOf("image/png")) },
            btn("📊 기록 분석", "#16A085") { startActivity(Intent(this, AnalysisActivity::class.java)) }
        ))

        col.addView(h("기록 주고받기"))
        col.addView(row(
            btn("📥 기록 가져오기", "#2980B9") { pickSeqJson.launch(arrayOf("application/json", "*/*")) },
            btn("📤 내보내기", "#16A085") { shareJson() }
        ))
        // v4.2: 폰·뮤뮤·PC 보스 통계를 깃허브 한 곳에 모아 자동으로 합친다
        col.addView(h("통계 자동 동기화 (PC · 폰 · 뮤뮤)"))
        col.addView(body("깃허브 열쇠가 있으면 켤 때 · 판이 끝날 때 · 3분마다 자동으로 맞춥니다."))
        statsInfoView = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12f
            setLineSpacing(0f, 1.2f)
            setPadding(0, dp(6), 0, dp(2))
        }
        col.addView(statsInfoView)
        col.addView(btn("🔄 지금 동기화", "#16A085") {
            if (!StatsSync.active(this)) toast("깃허브 열쇠를 먼저 넣어 주세요 (맨 아래 '깃허브')")
            else StatsSync.syncAsync(this, force = true) { runOnUiThread { toast("동기화했습니다"); refresh() } }
        })

        // 맨 아래 작은 글자 — 눌러야만 깃허브 자동 저장 화면(열쇠 넣는 곳)이 열린다 (v2.9)
        col.addView(TextView(this).apply {
            text = "깃허브"
            setTextColor(DIM); textSize = 11f
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            gravity = Gravity.END
            setPadding(dp(8), dp(18), dp(8), dp(8))
            setOnClickListener { startActivity(Intent(this@MainActivity, GitHubActivity::class.java)) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    /** [⏸ 일시정지] / [▶ 재개] — 화면 공유는 그대로 두고 보스 인식만 멈췄다 켠다 (게임 위 [보스설정] 메뉴와 같은 기능) */
    private fun togglePause() {
        if (!Bus.running) { toast("감시 중이 아닙니다"); return }
        val pausing = !Bus.paused
        CaptureService.send(this, if (pausing) CaptureService.ACTION_PAUSE else CaptureService.ACTION_RESUME)
        Bus.paused = pausing
        Bus.settingsChanged()
        toast(if (pausing) "인식을 잠시 멈췄습니다" else "인식을 다시 시작합니다")
        refresh()
    }

    /** 배속 고정 ⇄ 자동 버튼 글자·색 */
    private fun syncSpeedBtn() {
        val b = speedLockBtn ?: return
        val locked = Prefs.speedLock(this)
        b.text = if (locked) "🔒 배속 고정 (2x 고정 중)" else "🔓 배속 자동 인식 중"
        b.setBackgroundColor(Color.parseColor(if (locked) "#16A085" else "#9B59B6"))
    }

    /** 보스 사진 스타일을 바꾼다 (게임 위 [위치조절 → 세부설정] 과 같은 설정) */
    private fun setStyle(v: String) {
        Prefs.setBossStyle(this, v)
        syncStyleBtns()
        Bus.settingsChanged()
        toast(when (v) {
            Prefs.STYLE_WHEEL -> "회전 스타일 — 지금 보스가 가운데 큰 원, 지난 보스는 점점 작게"
            Prefs.STYLE_STACK -> "겹침 스타일 — 지금 보스가 가운데 큰 원, 지난 보스는 같은 크기로 겹쳐서"
            else -> "기존 스타일 — 보스 사진이 한 줄로 보입니다"
        })
    }

    /** 스타일 버튼 색과 스타일별 설정 묶음을 맞춘다 */
    private fun syncStyleBtns() {
        val st = Prefs.bossStyle(this)
        val wheel = Prefs.circleStyle(this)
        styleWheelBtn?.setBackgroundColor(Color.parseColor(if (st == Prefs.STYLE_WHEEL) "#1ABC9C" else "#3C4B5A"))
        styleStackBtn?.setBackgroundColor(Color.parseColor(if (st == Prefs.STYLE_STACK) "#1ABC9C" else "#3C4B5A"))
        styleStripBtn?.setBackgroundColor(Color.parseColor(if (st == Prefs.STYLE_STRIP) "#1ABC9C" else "#3C4B5A"))
        wheelBox?.visibility = if (wheel) View.VISIBLE else View.GONE
        stripBox?.visibility = if (wheel) View.GONE else View.VISIBLE
        val n = Prefs.wheelSlots(this)
        for ((k, b) in wheelSlotBtns) b.setBackgroundColor(Color.parseColor(if (k == n) "#1ABC9C" else "#3C4B5A"))
    }

    // ── 화면 부품 ───────────────────────────────────────────────

    private fun h(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(ACCENT); textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(16), 0, dp(6))
    }

    /** 설명서의 그 부분으로 바로 가는 작은 글자 링크 (긴 설명 대신) */
    private fun guideLink(text: String, section: String) = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor("#FF5DADE2")); textSize = 12f
        paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
        setPadding(dp(2), dp(4), dp(2), dp(4))
        setOnClickListener {
            startActivity(Intent(this@MainActivity, ManualActivity::class.java).putExtra(ManualActivity.EXTRA_SECTION, section))
        }
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(DIM); textSize = 12f
        setLineSpacing(0f, 1.2f)
    }

    private fun btn(text: String, color: String, action: () -> Unit) = Button(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor(color))
        isAllCaps = false
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).also { it.setMargins(0, dp(4), 0, dp(4)) }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        for (v in views) addView(v, LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also { it.setMargins(dp(2), dp(2), dp(2), dp(2)) })
    }

    private fun check(text: String, initial: Boolean, onSet: (Boolean) -> Unit) = CheckBox(this).apply {
        this.text = text; setTextColor(Color.WHITE); textSize = 13f
        isChecked = initial
        setOnCheckedChangeListener { _, v -> onSet(v) }
    }

    private fun slider(label: String, from: Int, to: Int, initial: Int,
                       unit: String, onSet: (Int) -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val tv = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12f
            text = "$label: $initial$unit"
        }
        val sb = SeekBar(this).apply {
            // setMax/setProgress 를 직접 호출한다 (max 는 kotlin.math.max 와 이름이 겹친다)
            setMax(to - from)
            setProgress((initial - from).coerceIn(0, to - from))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    tv.text = "$label: ${from + p}$unit"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    onSet(from + (s?.progress ?: 0))
                }
            })
        }
        box.addView(tv); box.addView(sb)
        return box
    }

    // ── 동작 ─────────────────────────────────────────────────────

    /**
     * 루트 권한으로 '화면 공유 항상 허용' (앱 권한 PROJECT_MEDIA) 을 켜거나 끈다.
     * 켜 두면 안드로이드 13 이하에서는 [시작] 할 때 확인창 없이 바로 시작된다.
     * 루트 요청 창이 뜰 수 있어 백그라운드에서 돌리고, 15초 안에 끝나지 않으면 실패로 본다.
     */
    private fun setProjectionAppOp(allow: Boolean) {
        val cmd = "appops set $packageName PROJECT_MEDIA ${if (allow) "allow" else "default"}"
        toast("루트 권한을 요청합니다… (뜨는 창에서 허용해 주세요)")
        Thread {
            val ok = try {
                val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
                val done = p.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)
                if (!done) { p.destroy(); false } else p.exitValue() == 0
            } catch (_: Exception) { false }
            runOnUiThread {
                if (ok) {
                    toast(if (allow) "설정했습니다. 다음 [시작] 부터 확인창 없이 시작됩니다" else "되돌렸습니다")
                    Bus.log(if (allow) "🔓 화면 공유 확인창을 없앴습니다. (루트)" else "↺ 화면 공유 확인창을 다시 띄우도록 되돌렸습니다.")
                } else {
                    toast("루트 권한이 없거나 거부되었습니다")
                    Bus.log("⚠️ 루트 권한이 없어 확인창을 없애지 못했습니다. 뮤뮤플레이어는 설정에서 '루트 권한' 을 켠 뒤 다시 눌러 주세요.")
                }
            }
        }.start()
    }

    private fun startCapture() {
        // 사진이 하나도 없어도 시작한다 — 시작해야 게임 위 [보스설정 → 보스캡처] 로 사진을 찍을 수 있다
        val noPhotos = templates.count() == 0
        if (!OverlayService.canDraw(this)) {
            toast("게임 위에 사진을 띄우려면 '다른 앱 위에 표시'를 허용해 주세요")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")))
            return
        }
        if (Prefs.useA11y(this)) {
            // 접근성 방식 — 확인창 없이 바로 시작
            if (!BossA11yService.isOn(this)) { showA11yGuide(); return }
            // 설정에는 켜져 있는데 실제로는 멈춰 있는 경우 (앱 강제 종료·절전·업데이트 뒤) — 껐다 켜야 다시 붙는다
            if (BossA11yService.instance == null) { showA11yStuck(); return }
            CaptureService.startA11y(this, GameMode.from(Prefs.mode(this)),
                Prefs.downscale(this), Prefs.intervalMs(this))
            Toast.makeText(this,
                if (noPhotos) "감시를 시작했습니다. 게임 위 [보스설정 → 보스캡처] 로 보스 사진을 등록하세요"
                else "감시를 시작했습니다. 게임을 켜세요", Toast.LENGTH_LONG).show()
            moveTaskToBack(true)
            return
        }
        if (noPhotos) toast("아직 등록된 사진이 없어요. 시작한 뒤 게임 위 [보스설정 → 보스캡처] 로 등록하세요")
        projectionLauncher.launch(CaptureService.captureIntent(this))
    }

    /**
     * 접근성이 설정에는 켜져 있는데 실제로는 멈춘 상태.
     * 안드로이드는 앱이 강제 종료되거나(앱 정보 → 강제 중지, 절전이 앱을 재움, 앱 업데이트 직후 등)
     * 접근성 서비스가 한 번 끊기면, 스위치는 '켜짐' 으로 남겨 둔 채 다시 붙여 주지 않는 경우가 있다.
     * 앱이 스스로 다시 켤 방법은 없어서(보안상 막혀 있음) 사용자가 한 번 껐다 켜야 한다.
     */
    private fun showA11yStuck() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("접근성을 한 번 껐다 켜 주세요")
            .setMessage(
                "접근성 스위치는 켜져 있는데, 휴대폰이 운빨보스알림을 잠시 멈춰 둔 상태예요. " +
                "(앱 강제 종료 · 배터리 절전 · 업데이트 뒤에 가끔 생깁니다)\n\n" +
                "1. [접근성 설정 열기] → '설치된 앱' → '운빨보스알림'\n" +
                "2. 스위치를 껐다가 다시 켭니다\n" +
                "3. 돌아와서 [시작]\n\n" +
                "자주 생기면 메인 화면 '🔋 배터리 절전에서 빼기' 를 해 두세요."
            )
            .setPositiveButton("접근성 설정 열기") { _, _ ->
                try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (_: Exception) {}
            }
            .setNeutralButton("화면 공유로 시작") { _, _ ->
                Prefs.setUseA11y(this, false); refresh()
                projectionLauncher.launch(CaptureService.captureIntent(this))
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    /**
     * 배터리 절전 예외 설정 화면을 연다.
     * 절전이 앱을 재우면 접근성이 '켜짐' 으로 남은 채 멈출 수 있다. 권한 없이 설정 화면만 열어 준다.
     */
    private fun openBatterySettings() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("배터리 절전에서 빼기")
            .setMessage(
                "휴대폰이 배터리를 아끼려고 운빨보스알림을 재우면 접근성이 멈출 수 있어요.\n\n" +
                "• 갤럭시: [설정 열기] → 운빨보스알림 → 배터리 → '제한 없음'\n" +
                "   (또는 설정 → 배터리 → 백그라운드 사용 제한 → '절전 예외 앱' 에 운빨보스알림 추가)\n" +
                "• 그 밖의 폰: 목록에서 운빨보스알림을 찾아 '최적화 안 함' 으로 바꿉니다."
            )
            .setPositiveButton("설정 열기") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) {}
                }
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    /**
     * 접근성 켜는 법 안내.
     * 직접 설치한 앱(APK)은 안드로이드 13부터 접근성을 켜기 전에 '제한된 설정 허용' 을 먼저 해야 한다.
     */
    private fun showA11yGuide() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("접근성 켜기")
            .setMessage(
                "1. [접근성 설정 열기] → '설치된 앱' (또는 '다운로드한 앱') → '운빨보스알림' → 켜기\n\n" +
                "⚠ '운빨보스알림' 이 회색이라 안 눌리면 (처음엔 대부분 이래요):\n" +
                "   ① 회색 운빨보스알림을 한 번 누르고 뜨는 창에서 [확인]\n" +
                "   ② [앱 정보 열기] → 오른쪽 위 ⋮ → '제한된 설정 허용'\n" +
                "   ③ 다시 1번\n\n" +
                "켜 두면 다음부터 [시작] 할 때 '화면을 공유하시겠습니까?' 창이 뜨지 않습니다. " +
                "화면은 폰 안에서만 보스와 비교하고 어디로도 보내지 않습니다.\n\n" +
                "※ 안드로이드가 화면 찍는 간격을 제한해서 화면 공유 방식보다 조금 느립니다 (약 0.4초마다)."
            )
            .setPositiveButton("접근성 설정 열기") { _, _ ->
                try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (_: Exception) {}
            }
            .setNeutralButton("앱 정보 열기") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")))
                } catch (_: Exception) {}
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun shareJson() {
        val store = seqRepo.load()
        if (store.games.isEmpty()) { toast("내보낼 기록이 없습니다"); return }
        val f = seqRepo.exportJson(store) ?: run { toast("내보내기 실패"); return }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
            startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "기록 보내기"))
        } catch (e: Exception) {
            toast("공유 실패: ${e.message}")
        }
    }

    private fun refresh() {
        if (!::statusView.isInitialized) return
        updateBackupStatus()
        val usePc = Prefs.usePcTemplates(this)
        val m = GameMode.from(Prefs.mode(this))
        val targets = BossCatalog.watchList(m) + PcDefaults.lobbiesFor(m)
        val done = targets.count { templates.hasUserShot(it, m) }
        sourceView?.text = (if (usePc) "🧩 기본 사진 그대로 — 내가 등록한 보스만 내 사진으로 바뀜\n"
                else "🆕 직접 새로 등록 — 내 사진은 엄격한 기준, 등록 안 한 보스는 기본 사진\n") +
                "내가 등록한 사진: ${Prefs.userTemplates(this).size}장 · ${m.label} 등록 현황 $done/${targets.size}"
        val a11y = Prefs.useA11y(this)
        val a11yOn = BossA11yService.isOn(this)
        val a11yLive = BossA11yService.instance != null
        val canDraw = OverlayService.canDraw(this)
        permView?.text =
            (if (canDraw) "✔ ① 다른 앱 위에 표시 — 켜짐" else "✖ ① 다른 앱 위에 표시 — 꺼짐 (게임 위에 보스 사진을 띄우는 데 필요)") + "\n" +
            when {
                a11yOn && a11yLive -> "✔ ② 접근성 — 켜짐"
                a11yOn -> "⚠ ② 접근성 — 켜져 있지만 멈춘 상태 → 접근성에서 껐다가 다시 켜 주세요"
                else -> "✖ ② 접근성 — 꺼짐 (게임 화면에서 보스를 찾는 데 필요)"
            }
        projBtn?.setBackgroundColor(Color.parseColor(if (!a11y) "#1ABC9C" else "#3C4B5A"))
        a11yBtn?.setBackgroundColor(Color.parseColor(if (a11y) "#1ABC9C" else "#3C4B5A"))
        a11yOnBtn?.visibility = if (a11y && !a11yOn) View.VISIBLE else View.GONE
        findGameBtn?.visibility = if (a11y && a11yOn) View.VISIBLE else View.GONE
        methodView?.text = if (!a11y)
            "📺 화면 공유 — 가장 빠름. [시작] 할 때 확인창이 뜹니다."
        else if (a11yOn)
            "♿ 접근성 — 켜짐 ✔ (확인창 없이 시작)\n" +
            "감시 화면: " + (Bus.gameLabel?.let { "$it (화면 #${Bus.gameDisplay})" }
                ?: "게임을 켜면 자동으로 찾아서 그 화면(뮤뮤 탭)에 보스 사진을 띄웁니다") +
            (if (Bus.overlayDisplay >= 0) " · 보스 사진 표시: 화면 #${Bus.overlayDisplay}" else "")
        else
            "♿ 접근성 — 아직 꺼져 있음. 아래 [접근성 켜러 가기] 로 한 번만 켜 주세요."
        snapsBtn?.text = "📸 캡처함 (${Snaps.count(this)}장) — 게임 중 찍은 화면을 잘라 등록"
        val gal = Prefs.pickFromGallery(this)
        addBtn?.text = if (gal) "📷 사진 추가 — 사진첩에서 스크린샷 골라 보스·로비 잘라 넣기"
        else "📁 사진 추가 — 파일에서 잘라 둔 PNG 가져오기"
        addWhereBtn?.text = "가져올 곳: ${if (gal) "사진첩 (기본)" else "파일"}  · 눌러서 바꾸기"
        sourceBtn?.text = if (usePc) "🆕 '직접 새로 등록' 방식으로 바꾸기" else "🧩 '기본 사진 그대로' 방식으로 바꾸기"
        // 로비 인식으로 서비스가 모드를 바꿨을 수 있으니 저장된 값을 다시 읽는다
        mode = GameMode.from(Prefs.mode(this))
        modeBtn?.let { b ->
            b.text = if (mode == GameMode.INVASION) "🔥 현재 모드: 침공  (눌러서 태초로)" else "🟢 현재 모드: 일반(태초)  (눌러서 침공으로)"
            b.setBackgroundColor(Color.parseColor(if (mode == GameMode.INVASION) "#8E44AD" else "#2C8C6E"))
        }
        val all = BossCatalog.watchList(mode)
        val avail = templates.availableBosses(all, mode).size
        val voices = java.io.File(filesDir, "voices").listFiles { f -> f.name.lowercase().endsWith(".mp3") }?.size ?: 0
        val lobbyFiles = listOf("태초로비.png", "침공로비.png") + PcDefaults.COMMON_FILES
        val lobbies = lobbyFiles.count { java.io.File(java.io.File(filesDir, "templates"), it).exists() }
        resView.text = "게임 위 보스 사진  ${AssetInstaller.displayCount(this)}종\n" +
                "인식용 사진  ${templates.count()}장 (이 모드에서 ${avail}/${all.size}종 인식 가능)\n" +
                "로비 화면  ${lobbies}/5 (태초로비 · 침공로비 · 공통로비 1·2·3)\n" +
                "음성 MP3  ${voices}개 · 위험 경보음 ${AssetInstaller.alarmCount(this)}개"

        startBtn.text = if (Bus.running) "멈춤" else "시작"
        startBtn.setBackgroundColor(Color.parseColor(if (Bus.running) "#C0392B" else "#16A085"))
        pauseBtn?.let { b ->
            b.visibility = if (Bus.running) View.VISIBLE else View.GONE
            b.text = if (Bus.paused) "▶ 재개 (보스 인식 다시 시작)" else "⏸ 일시정지 (보스 인식만 잠깐 멈춤)"
            b.setBackgroundColor(Color.parseColor(if (Bus.paused) "#27AE60" else "#7F8C8D"))
        }
        syncSpeedBtn()
        syncStyleBtns()

        val order = Bus.activated
        val sb = StringBuilder()
        sb.append(when {
            !Bus.running -> "○ 멈춤"
            Bus.paused -> "⏸ 일시정지 — [▶ 재개] 를 누르면 다시 인식합니다"
            Bus.lobby -> "● 감시 중 · 로비"
            else -> "● 감시 중"
        }).append("   ")
        sb.append(mode.label).append(" 모드 · ").append(
            if (Prefs.speedLock(this)) PcDefaults.speedLabel(mode, true)
            else "배속 자동" + if (Bus.running) " (지금 ${Bus.speed}배속)" else ""
        ).append('\n')
        if (order.isEmpty()) {
            sb.append("아직 인식된 보스가 없습니다")
        } else {
            val main = order.count { !BossCatalog.isUncounted(it, mode) }
            sb.append("인식 ${order.size}마리 (일반 ${main}마리)\n")
            sb.append(order.joinToString(" → "))
        }
        Bus.boss80R?.let { sb.append("\n🎯 80R 특수 확정: $it") }
        Bus.predicted?.let { sb.append("\n🔮 80R 예상: $it (${Bus.predictedConf.toInt()}%)") }
        statusView.text = sb.toString()
        statsInfoView?.text = StatsSync.statusLine(this)

        if (logView.text.isEmpty() && Bus.logs.isNotEmpty()) {
            logView.text = Bus.logs.joinToString("\n")
        }
    }

    private fun appendLog(line: String) {
        logView.append(if (logView.text.isEmpty()) line else "\n$line")
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun queryName(u: Uri): String? {
        try {
            contentResolver.query(u, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && c.moveToFirst()) return c.getString(i)
            }
        } catch (_: Exception) {
        }
        return u.lastPathSegment
    }

    private fun toast(s: String) =
        Toast.makeText(this, s, Toast.LENGTH_SHORT).also { it.setGravity(Gravity.BOTTOM, 0, 200) }.show()

    override fun onResume() {
        super.onResume()
        Bus.onLog = { appendLog(it) }
        Bus.onExit = { finishAndRemoveTask() }
        Bus.addChangeListener(changeListener)
        Bus.recordedGames = seqRepo.load().games.size
        refresh()
        // v4.2: PC·폰·뮤뮤 통계를 뒤에서 맞추고, 끝나면 화면 글을 갱신한다
        StatsSync.syncAsync(this) { runOnUiThread { refresh() } }
        // 인터넷이 끊겨서 못 올린 사진이 있으면 다시 올린다
        GitHubSync.flush(this)
        // 새 버전이 나왔는지 확인한다 (10분에 한 번)
        checkForUpdate()
    }

    override fun onDestroy() {
        Bus.onLog = null
        Bus.onExit = null
        Bus.removeChangeListener(changeListener)
        try { speaker.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    companion object {
        /** 새 버전 확인은 앱을 켠 뒤 한 번만 (화면을 돌릴 때마다 다시 묻지 않게) */
        @Volatile private var lastUpdateCheckAt = 0L
        private val BG = Color.parseColor("#FF18222C")
        private val CARD = Color.parseColor("#FF223040")
        private val ACCENT = Color.parseColor("#FF1ABC9C")
        private val DIM = Color.parseColor("#FF8C9BA6")
    }
}
