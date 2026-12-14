package tv.gapja.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import org.opencv.core.Mat
import tv.gapja.monitor.core.BossCatalog
import tv.gapja.monitor.core.CondKey
import tv.gapja.monitor.core.GameArea
import tv.gapja.monitor.core.GameMode
import tv.gapja.monitor.core.GameSession
import tv.gapja.monitor.core.MatchOutcome
import tv.gapja.monitor.core.Matcher
import tv.gapja.monitor.core.Predictor
import tv.gapja.monitor.core.SeqStore
import tv.gapja.monitor.core.SpeedTiming
import tv.gapja.monitor.core.StatTiers
import tv.gapja.monitor.core.StatTracker
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * 화면을 계속 들여다보며 보스를 찾아내는 서비스.
 *
 * ⚠️ [안드로이드 제약 — 알고 쓰셔야 합니다]
 *   • 화면 캡처는 세션마다 사용자 동의가 필요하다. (앱을 다시 켜면 다시 떠요)
 *   • 상태바에 '화면 공유 중' 칩이 계속 표시된다. 숨길 수 없다.
 *   • **화면이 잠기면 캡처가 자동으로 끊긴다.** (Android 15 QPR1 이상)
 *     게임을 하는 중에는 화면이 켜져 있으니 실사용에는 문제가 없다.
 *   • 포그라운드 서비스 + mediaProjection 타입이 필수다. (매니페스트 참고)
 */
class CaptureService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private lateinit var templates: TemplateStore
    private lateinit var seqRepo: SeqRepo
    private lateinit var speaker: Speaker
    private val matcher = Matcher(CvOps)

    @Volatile private var running = false
    private var session = GameSession(GameMode.INVASION)
    private lateinit var seq: SeqStore

    /** 깐깐 검사 대상의 연속 인식 횟수 */
    private val streak = HashMap<String, Int>()

    /** 핸드폰이면 true (뮤뮤·x86 에뮬레이터는 false) — 폰 전용 오인식 방지에 쓴다 */
    private val isPhoneDevice: Boolean = AssetInstaller.deviceTemplateFolder() == "templates_phone"

    /** 오인식 차단 로그는 30초에 한 번만 (로그 도배 방지) */
    private var lastGuardLogAt = 0L

    /** 화면을 이 비율로 줄여서 매칭한다 (1.0 = 원본). 작을수록 빠르다 */
    private var downscale = 0.5

    /** 한 바퀴 돌고 쉬는 시간(ms) */
    private var intervalMs = 150L

    /** [캡처] 버튼 — 다음 프레임을 사진으로 저장한 뒤 부를 함수 */
    @Volatile private var pendingSnap: ((Bitmap?) -> Unit)? = null

    // ── 로비 인식 (PC monitor 와 같다) ──
    /** 다음 로비 검사 시각 */
    private var lobbyNextCheck = 0L
    /** 로비로 초기화한 직후 잠깐 보스 검사를 쉰다 (PC: 2초) */
    private var lobbyQuietUntil = 0L
    /**
     * 지금 로비 화면에 있는지.
     * 로비 화면에도 보스 그림이 나오는 곳이 있어서, 로비에 있는 동안은 보스 검사를 아예 쉰다.
     * 로비가 [LOBBY_EXIT_MS] 동안 안 보여야 다시 보스를 찾는다.
     */
    private var inLobby = false
    private var lobbyLastSeen = 0L

    /** [보스설정 → 일시정지] — 화면 공유는 유지한 채 인식만 멈춘다 (다시 켤 때 동의 창이 안 뜬다) */
    @Volatile private var paused = false

    // ── 배속 (배속 고정을 끈 경우만 화면에서 인식) ──
    private var speedNextCheck = 0L
    /** 지금 게임 배속 — 고정이면 2 */
    private var currentSpeed = 2
    /** v5.6: 배속 버튼(▶x2) 색으로 1배속/2배속 읽기 */
    private var speedReader: SpeedReader? = null
    private var speedReaderTried = false
    /** 같은 결과가 2번 연달아 나와야 바꾼다 */
    private var speedCand = 0
    private var speedCandN = 0
    /** 버튼에서 마지막으로 배속을 읽은 시각 (이 동안은 등록 사진으로 찾지 않는다) */
    private var speedSeenAt = 0L
    /** 버튼 자리를 찾았다고 로그로 알렸는지 */
    private var speedLockLogged: Double? = null
    /** 마지막으로 화면에서 확인한 배속 — 새 판이 시작될 때 이것부터 쓴다 (아직 모르면 2 = 알림이 늦지 않게) */
    private var lastAutoSpeed = 2
    /** v5.7: 배속이 '언제' 바뀌었는지 (누른 뒤 도는 그림자 각도로 추정) → 그때부터 경보 시간을 다시 계산 */
    private val speedTiming = SpeedTiming(SpeedReader.SWEEP_MS)
    /** v5.7: 배속 버튼 자리를 찾은 뒤 그 둘레만 자주 읽는다 */
    private var speedRoi: Mat? = null
    private var speedRoiOffX = 0
    private var speedRoiOffY = 0
    private var speedFastAt = 0L
    /** 띠의 왼쪽(게임 화면 왼쪽)과 화면 한 장의 가로 크기 — 배속 버튼 둘레만 잘라 읽을 자리 계산용 */
    private var statBandX0 = 0
    private var statFrameW = 0

    // ── 위험 경보 타이머 (PC schedule_warning) ──
    private class Warn(val boss: String, val mode: GameMode, val base: Double, val gen: Int) {
        var progress = 0.0
        var lastT = SystemClock.elapsedRealtime()
        /** 타이머를 건 시각 — 배속이 바뀐 시각을 거슬러 고칠 때 이보다 앞으로는 안 간다 (v5.7) */
        val startT = lastT
    }
    private val warns = ArrayList<Warn>()
    /** v5.9: 이번 판에 위험 경보가 울린 보스 — 회전 스타일 가운데 원 테두리를 다 줄어든 채로 둔다 */
    private val warnFired = HashSet<String>()
    /** 판이 바뀔 때마다 올라간다 — 이전 판 경보가 새 판에 울리지 않게 */
    private var gameGen = 0
    private var warnTickerPosted = false

    // ── 능력치 알림 (v5.3) — 방깍 · 공증 · 공속 · 마법회복 ──
    private var statReader: StatReader? = null
    private var statReaderTried = false
    private val statTrackers: Map<String, StatTracker> = StatTiers.ALL.associate { it.key to StatTracker() }
    /** 다음에 능력치 줄을 읽을 시각 (1초에 한 번) */
    private var statNextAt = 0L
    /** 이번 장에서 잘라 둔 능력치 띠 (색, 원래 크기) — analyze 가 쓰고 푼다 */
    private var statBand: Mat? = null
    private var statBandScale = 1.0
    private var statWarned = false
    /** 띠를 자른 화면 정보 (능력치 줄 위치 기록용) · 화면 크기가 바뀌면 다시 찾는다 (v5.4) */
    private var statBandY0 = 0
    private var statFrameH = 0
    private var statFrameKey = 0L
    /** 지금 고정된 배율을 로그로 알렸는지 */
    private var statLockLogged: Double? = null
    /** 80R 보스가 인식된 순간의 능력치 (판이 끝날 때 판 기록과 함께 서버로) — v5.5 */
    private var stat80: Map<String, Int>? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        AssetInstaller.installIfNeeded(this)
        templates = TemplateStore(this)
        seqRepo = SeqRepo(this)
        seq = seqRepo.load()
        speaker = Speaker(this)
        StatsSync.syncAsync(this, force = true)   // v4.2: 켜자마자 PC·폰·뮤뮤 통계 맞추기
        handlerOn().postDelayed(syncTick, SYNC_TICK_MS)
        // startForeground 는 onStartCommand 에서 방식(화면 공유 / 접근성)에 맞는 종류로 부른다
        // 메인 화면을 거치지 않고(게임 위 [시작]) 켜질 수도 있으니 여기서도 OpenCV 를 불러 둔다
        try { org.opencv.android.OpenCVLoader.initLocal() } catch (_: Throwable) {}
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                startForegroundFor(projection = true)
                val code = intent.getIntExtra(EXTRA_CODE, 0)
                val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
                val mode = GameMode.from(intent.getStringExtra(EXTRA_MODE))
                downscale = intent.getDoubleExtra(EXTRA_DOWNSCALE, 0.5)
                intervalMs = intent.getLongExtra(EXTRA_INTERVAL, 150L)
                if (data != null) beginCapture(code, data, mode)
                else failStart("화면 공유 정보가 비어 있습니다.")
            }
            // 접근성 방식 — 확인창 없이 시작
            ACTION_START_A11Y -> {
                startForegroundFor(projection = false)
                val mode = GameMode.from(intent.getStringExtra(EXTRA_MODE))
                downscale = intent.getDoubleExtra(EXTRA_DOWNSCALE, 0.5)
                intervalMs = intent.getLongExtra(EXTRA_INTERVAL, 150L)
                handlerOn().post { beginA11y(mode) }
            }
            // 감시 루프는 capture 스레드에서 판 상태를 읽고 쓰므로,
            // 판 상태를 바꾸는 동작도 같은 스레드에서 차례로 처리한다 (동시 접근 충돌 방지)
            ACTION_STOP -> if (running) handlerOn().post { stopEverything() } else stopEverything()
            ACTION_UNDO -> handlerOn().post { undoLast() }
            ACTION_PAUSE -> handlerOn().post {
                paused = true; Bus.paused = true
                synchronized(warns) { warns.clear(); warnFired.clear(); publishWarnRings() }
                Bus.log("⏸ [일시정지] 화면 공유는 유지한 채 인식을 멈췄습니다. [재개] 로 바로 다시 시작합니다.")
                updateNotification("일시정지 · ${session.mode.label}")
                Bus.onState(session, seq)
            }
            // 결제·금융 앱이 앞에 떴다 (접근성이 켜져 있을 때 알아챈다) — 화면 공유를 바로 끊는다
            // (자동 멈춤은 없앴다 — 결제·금융 앱 알림은 무시한다. 멈춤·일시정지는 버튼으로만)
            ACTION_SECURE_APP -> {}
            ACTION_RESUME -> handlerOn().post {
                lastActiveAt = System.currentTimeMillis()
                paused = false; Bus.paused = false
                lobbyNextCheck = 0L; inLobby = false
                Bus.log("▶️ [재개] 보스 인식을 다시 시작합니다.")
                updateNotification("감시 중 · ${session.mode.label} (${PcDefaults.speedLabel(session.mode, Prefs.speedLock(this))})")
                Bus.onState(session, seq)
            }
            ACTION_RESET -> handlerOn().post {
                if (session.activationOrder.isNotEmpty()) Bus.log("🔄 [리셋] 보스 사진을 초기화합니다.")
                endGame()
            }
            // [보스설정 → 종료] 감시·오버레이를 멈추고 앱을 닫는다
            ACTION_EXIT -> {
                val doExit = {
                    if (running || projection != null) stopEverything()
                    else { OverlayService.stop(this); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                    Bus.exitApp()
                }
                if (running) handlerOn().post { doExit() } else doExit()
            }
            ACTION_TOGGLE_MODE -> handlerOn().post { toggleModeByHand() }
            ACTION_MISFIRE -> handlerOn().post { reportMisfire() }
            ACTION_MODE -> {
                val m = GameMode.from(intent.getStringExtra(EXTRA_MODE))
                handlerOn().post {
                    session.mode = m
                    streak.clear()
                    Bus.onState(session, seq)
                    Prefs.setMode(this, m.key)
                    updateNotification("감시 중 · ${m.label} (${PcDefaults.speedLabel(m, Prefs.speedLock(this))})")
                }
            }
        }
        return START_NOT_STICKY
    }

    // ── 캡처 시작 / 종료 ──────────────────────────────────────────

    private fun beginCapture(code: Int, data: Intent, mode: GameMode) {
        if (running) return
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = try {
            mgr.getMediaProjection(code, data)
        } catch (e: Exception) {
            Log.e(TAG, "동의 토큰이 유효하지 않습니다", e); null
        } ?: run { failStart("화면 캡처 권한을 받지 못했습니다."); return }

        projection = proj
        session = GameSession(mode)
        streak.clear()

        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Bus.log("⏹ 화면 공유가 중단되었습니다. (화면 잠김 또는 사용자 중지) " +
                        "게임 위 [보스설정 → 시작] 으로 바로 다시 켤 수 있습니다.")
                if (running) handlerOn().post { stopEverything(keepOverlay = true) }
                else stopEverything(keepOverlay = true)
            }
        }, handlerOn())

        // 감시 영역 = 폰(태블릿) 화면 전체 (상태바·내비게이션 바까지 포함한 실제 크기)
        val dm: DisplayMetrics = resources.displayMetrics
        // v6.1: 4K 처럼 아주 큰 화면은 짧은 변 1440 으로 줄여서 받는다 (인식은 어차피 짧은 변 1080 기준으로 맞춘다)
        val (w, h, dpi) = captureSize()
        try {
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            virtualDisplay = proj.createVirtualDisplay(
                "BossCapture", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader!!.surface, null, handlerOn()
            )
        } catch (e: Exception) {
            Log.e(TAG, "가상 화면 생성 실패", e)
            try { reader?.close() } catch (_: Exception) {}
            try { proj.stop() } catch (_: Exception) {}
            reader = null; projection = null
            failStart("화면을 읽을 준비를 하지 못했습니다. (${e.javaClass.simpleName})")
            return
        }

        viaA11y = false
        markStarted(mode)
        Bus.log("▶ 감시를 시작했습니다. (화면 공유 · ${w}×${h}, 축소 ${(downscale * 100).toInt()}%, " +
                "${intervalMs}ms 간격, 템플릿 ${templates.count()}장)")
        logZones()
        handlerOn().post(loop)
    }

    /** 감시가 실제로 시작됐을 때 공통 처리 */
    private fun markStarted(mode: GameMode) {
        running = true
        Bus.running = true
        Bus.mode = mode
        Bus.onState(session, seq)
        OverlayService.start(this)
        currentSpeed = if (Prefs.speedLock(this)) 2 else lastAutoSpeed
        speedCand = 0; speedCandN = 0
        speedTiming.reset(currentSpeed)
        Bus.speed = currentSpeed
        lobbyNextCheck = 0L; lobbyQuietUntil = 0L; inLobby = false
        lastNoticeLobby = null
        paused = false; Bus.paused = false
        lastActiveAt = System.currentTimeMillis()
        handlerOn().removeCallbacks(idleTicker)
        handlerOn().postDelayed(idleTicker, IDLE_TICK_MS)
        Pool.sessionBegin(this)   // v5.2: 운영 시간 기록 시작
        updateNotification("감시 중 · ${session.mode.label} (${PcDefaults.speedLabel(session.mode, Prefs.speedLock(this))})")
    }

    /**
     * 포그라운드 서비스로 올린다 — 방식에 맞는 종류로.
     * Android 14부터 '화면 공유' 종류는 화면 공유 동의가 있어야만 쓸 수 있어서,
     * 접근성 방식에서는 '특수 용도(specialUse)' 종류를 쓴다.
     */
    private fun startForegroundFor(projection: Boolean) {
        val n = buildNotification("준비 중")
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n,
                    if (projection) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    else android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: Exception) {
            Log.e(TAG, "포그라운드 시작 실패", e)
        }
    }

    // ── 접근성 방식 ──────────────────────────────────────────────

    /** 접근성 방식으로 감시 중인지 */
    private var viaA11y = false
    /** 지금 화면을 찍는 중인지 (한 번에 한 장만) */
    private var a11yBusy = false
    /** 접근성 루프 횟수 (게임 화면을 아직 못 찾았으면 가끔 다시 찾는다) */
    private var a11yRounds = 0
    /** 접근성 화면 찍기 간격 — 안드로이드가 거절하면 늘린다 */
    private var a11yGapMs = 400L
    /** [캡처] 를 누른 시각 — 그 뒤에 찍기 시작한 화면만 캡처로 쓴다 (사진 줄이 찍히지 않게) */
    @Volatile private var pendingSnapAt = 0L

    private fun beginA11y(mode: GameMode) {
        if (running) return
        if (!BossA11yService.supported()) {
            failStart("접근성 화면 읽기는 안드로이드 11 이상에서만 됩니다."); return
        }
        if (BossA11yService.instance == null) {
            failStart("접근성 권한이 꺼져 있습니다. 메인 화면 '인식 방식' 에서 켜 주세요."); return
        }
        session.mode = mode
        viaA11y = true
        a11yBusy = false
        a11yRounds = 0
        // 게임이 어느 화면(뮤뮤 탭)에 있는지 먼저 찾는다
        BossA11yService.instance?.findGame()
        a11yGapMs = max(A11Y_MIN_GAP_MS, intervalMs)
        markStarted(mode)
        Bus.log("▶ 감시를 시작했습니다. (접근성 · 확인창 없음, 약 ${a11yGapMs}ms 간격, 템플릿 ${templates.count()}장)")
        logZones()
        handlerOn().post(a11yLoop)
    }

    /** 접근성 감시 루프 — 한 장 찍고, 분석하고, 잠깐 쉬고 다시 */
    private val a11yLoop = object : Runnable {
        override fun run() {
            if (!running || !viaA11y) return
            if (a11yBusy) return
            val svc = BossA11yService.instance
            if (svc == null) {
                Bus.log("⏹ 접근성 권한이 꺼져서 감시를 멈췄습니다.")
                stopEverything(keepOverlay = true)
                return
            }
            a11yBusy = true
            if (++a11yRounds % 8 == 0 && BossA11yService.gamePackage == null) svc.findGame()
            val startedAt = System.currentTimeMillis()
            svc.grab { bmp, err ->
                handlerOn().post {
                    a11yBusy = false
                    if (!running || !viaA11y) { bmp?.recycle(); return@post }
                    if (bmp == null) {
                        if (err == BossA11yService.ERROR_TOO_SOON) {
                            a11yGapMs = (a11yGapMs + 150).coerceAtMost(1200)
                        }
                    } else {
                        try { processBitmap(bmp, startedAt) } catch (e: Exception) { Log.w(TAG, "분석 오류", e) }
                    }
                    if (running && viaA11y) handlerOn().postDelayed(this, nextDelay(a11yGapMs))
                }
            }
        }
    }

    /** 접근성으로 찍은 화면 한 장을 처리한다 (캡처 요청 → 분석) */
    private fun processBitmap(bmp: Bitmap, startedAt: Long) {
        var handedOff = false
        pendingSnap?.let { cb ->
            if (startedAt >= pendingSnapAt) {
                pendingSnap = null
                cb(bmp)               // 자르기 화면이 이 비트맵을 쓴다 (여기서 지우지 않는다)
                handedOff = true
            }
        }
        if (paused) { if (!handedOff) bmp.recycle(); return }
        val w = bmp.width; val h = bmp.height
        val buf = java.nio.ByteBuffer.allocateDirect(w * h * 4)
        bmp.copyPixelsToBuffer(buf)
        buf.rewind()
        if (!handedOff) bmp.recycle()
        grabStatBand(buf, w, h, w * 4)   // v5.3: 능력치 띠 (색, 원래 크기)
        val full = CvOps.fromRgba(buf, w, h, w * 4)
        val eff = downscale * refScale(w, h)
        val scr = if (kotlin.math.abs(eff - 1.0) < 0.001) full else {
            val s2 = CvOps.resize(full, max(1, (w * eff).toInt()), max(1, (h * eff).toInt()))
            full.release(); s2
        }
        analyze(scr)
    }

    /**
     * 시작에 실패했을 때 — '감시 중' 표시를 되돌리고 서비스를 내린다.
     * 그래야 메인 화면 [시작] 을 다시 누를 수 있다.
     */
    private fun failStart(why: String) {
        Bus.log("❌ $why [시작] 을 다시 눌러 주세요.")
        running = false
        Bus.running = false
        Bus.onState(session, seq)
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
    }

    /** 지금 화면의 실제 크기 (회전하면 가로·세로가 바뀐다) */
    /**
     * v6.1: 화면 공유로 받을 크기 (가로, 세로, dpi).
     * 4K(짧은 변 2160) · QHD+ 태블릿처럼 짧은 변이 1440 보다 크면 1440 으로 줄여서 받는다.
     * 인식은 어차피 '짧은 변 1080' 기준으로 맞춰서 하므로 결과는 같고, 한 장에 드는 메모리 · 복사 시간 · 발열이 줄어든다.
     * (시험: 4K 세로 화면 그대로 0.950 · 1440 으로 줄여 받기 0.952 — 같은 사진으로 같은 점수)
     */
    private fun captureSize(): Triple<Int, Int, Int> {
        val (w, h) = screenSize()
        val dpi = resources.displayMetrics.densityDpi
        val short = min(w, h)
        if (short <= CAPTURE_MAX_SHORT) return Triple(w, h, dpi)
        val f = CAPTURE_MAX_SHORT.toDouble() / short
        val cw = max(2, (Math.round(w * f).toInt() / 2) * 2)
        val ch = max(2, (Math.round(h * f).toInt() / 2) * 2)
        return Triple(cw, ch, max(1, Math.round(dpi * f).toInt()))
    }

    private fun screenSize(): Pair<Int, Int> {
        val dm: DisplayMetrics = resources.displayMetrics
        var w = dm.widthPixels
        var h = dm.heightPixels
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val b = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) { w = b.width(); h = b.height() }
            } catch (_: Exception) {}
        }
        return w to h
    }

    /**
     * 화면이 회전하면(태블릿 가로/세로) 캡처 크기를 다시 맞춘다.
     * 그대로 두면 회전한 화면이 찌그러지거나 검은 띠가 생겨 인식이 안 된다.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (running) handlerOn().postDelayed({ resizeCapture() }, 300)
    }

    private fun resizeCapture() {
        val vd = virtualDisplay ?: return
        val (w, h, dpi) = captureSize()
        val old = reader
        if (old != null && old.width == w && old.height == h) return
        try {
            val nr = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            vd.resize(w, h, dpi)
            vd.surface = nr.surface
            reader = nr
            try { old?.close() } catch (_: Exception) {}
            Bus.log("🔄 화면이 회전해서 감시 크기를 다시 맞췄습니다. (${w}×${h})")
        } catch (e: Exception) {
            Log.w(TAG, "회전 대응 실패", e)
        }
    }

    /**
     * 감시를 멈춘다.
     * @param keepOverlay true 면 게임 위 [보스설정] 버튼은 남겨 둔다 —
     *        화면 공유가 OS 쪽에서 끊겼을 때 게임 화면에서 바로 [시작] 을 다시 누를 수 있게.
     */
    private fun stopEverything(keepOverlay: Boolean = false) {
        if (!running && projection == null) return
        running = false
        handler?.removeCallbacks(idleTicker)
        Pool.sessionEnd(this)   // 운영 시간 기록 마무리
        viaA11y = false
        endGame()
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        virtualDisplay = null; reader = null; projection = null
        if (!keepOverlay) OverlayService.stop(this)
        paused = false; Bus.paused = false; Bus.lobby = false
        Bus.running = false
        Bus.log("⏹ 감시를 멈췄습니다.")
        updateNotification("멈춤")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun handlerOn(): Handler {
        if (handler == null) {
            // ⚠️ apply { start() } 로 쓰면 이 클래스의 companion start() 와 이름이 겹친다.
            //    also { it.start() } 로 받는 쪽을 분명히 한다.
            thread = HandlerThread("capture").also { it.start() }
            handler = Handler(thread!!.looper)
        }
        return handler!!
    }

    // ── 감시 루프 ─────────────────────────────────────────────────

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                scanOnce()
            } catch (e: Exception) {
                Log.w(TAG, "스캔 중 오류", e)
            }
            if (running) handlerOn().postDelayed(this, nextDelay(intervalMs))
        }
    }

    /** 보스를 마지막으로 찾은 시각 (발열 줄이기: 찾은 직후에는 천천히) */
    private var lastFoundAt = 0L

    /**
     * 다음 검사까지 쉴 시간 — 발열 줄이기가 켜져 있으면 상황에 따라 늘린다.
     *   • 로비에 있거나 자르기 화면이 떠 있음 → 1초
     *   • 보스를 찾은 지 8초 안 (다음 보스는 한참 뒤에 나온다) → 3배
     *   • 평소 → 최소 0.3초
     */
    private fun nextDelay(base: Long): Long {
        if (!Prefs.powerSave(this)) return base
        val now = System.currentTimeMillis()
        return when {
            inLobby || Bus.cropVisible || Bus.zoneEditing || paused -> max(base, 1000L)
            now - lastFoundAt < 8000 -> max(base, 300L) * 3
            else -> max(base, 300L)
        }
    }

    private fun scanOnce() {
        val img = reader?.acquireLatestImage() ?: return
        var screen: Mat? = null
        try {
            val plane = img.planes[0]
            pendingSnap?.let { cb ->
                pendingSnap = null
                val f = grabSnapshot(plane, img.width, img.height)
                plane.buffer.rewind()
                cb(f)
            }
            // 일시정지 중에는 캡처(사진 찍기)만 되고 인식은 쉰다
            if (paused) return
            // v5.3: 능력치 숫자는 작아서 줄이면 못 읽는다 — 그 띠만 색 그대로, 원래 크기로 따로 잘라 둔다 (1초에 한 번)
            grabStatBand(plane.buffer, img.width, img.height, plane.rowStride)
            val full = CvOps.fromRgba(plane.buffer, img.width, img.height, plane.rowStride)
            // 화면을 '짧은 변 1080' 기준으로 맞춘 뒤 축소한다.
            // 그래서 폰·태블릿·뮤뮤플레이어처럼 해상도가 달라도 같은 보스 사진으로 인식된다.
            // (자르기 화면도 사진을 같은 기준으로 맞춰서 저장한다)
            val eff = downscale * refScale(img.width, img.height)
            screen = if (kotlin.math.abs(eff - 1.0) < 0.001) full else {
                val s = CvOps.resize(full, max(1, (img.width * eff).toInt()),
                    max(1, (img.height * eff).toInt()))
                full.release(); s
            }
        } finally {
            img.close()
        }
        val scr = screen ?: return
        analyze(scr)
    }

    /**
     * 한 화면을 분석한다 — 로비 → 배속 → 보스 순서.
     * 화면 공유 방식과 접근성 방식이 같은 분석을 쓴다. 끝나면 scr 을 풀어 준다.
     */
    private fun analyze(scr: Mat) {
        // v3.5: 감시 구역 — 이번 한 장에서 잘라 쓴 부분 화면들 (끝나면 모두 돌려준다)
        val made = ArrayList<Mat>()
        try {
            val now = System.currentTimeMillis()

            // 자르기 화면이 떠 있는 동안은 쉰다 (그 화면 속 게임 사진을 진짜 게임으로 착각하지 않게)
            // v3.6: 게임 위 [인식위치] 로 위치를 조절하는 동안에도 쉰다
            if (Bus.cropVisible || Bus.zoneEditing) return

            // v5.0: 가로 화면이면 그 안의 세로 게임 화면(양옆 검은 띠)을 찾아 둔다 — 기본 인식위치를 그 안에 맞추는 데 쓴다
            updateGameArea(scr, now)
            portraitK = portraitScale(scr)

            // 로비·공통로비·배속 표시는 전체 화면에서 찾는다 (v3.6)
            val lobbyRg = noZone

            // ① 로비 화면 — 인식되면 모드를 맞추고 보스 사진을 초기화한다
            if (now >= lobbyNextCheck) {
                lobbyNextCheck = now + LOBBY_CHECK_MS
                if (checkLobby(scr, now, lobbyRg)) {
                    if (!inLobby) { Bus.lobby = true; resetStats() }   // v5.3: 로비면 능력치도 비운다 (보스 초기화처럼)
                    inLobby = true; lobbyLastSeen = now
                    return
                }
                if (inLobby && now - lobbyLastSeen >= LOBBY_EXIT_MS) {
                    inLobby = false; Bus.lobby = false
                    Bus.log("🎮 로비를 벗어났습니다. 보스 인식을 다시 시작합니다.")
                }
            }
            // 로비에 있는 동안(로비 그림 속 보스 오인식 방지)과 초기화 직후에는 보스를 찾지 않는다
            if (inLobby || now < lobbyQuietUntil) return

            // v5.3: 능력치 줄 (잘라 둔 띠가 있을 때만 — 1초에 한 번)
            processStats(now)

            // ② 배속 — 배속 고정을 끈 경우만 화면에서 1배속/2배속을 읽는다
            //    v5.6: 배속 버튼(▶x2) 색으로 읽는 것이 기본 (능력치 띠와 함께, processStats 안에서).
            //    버튼을 아직 못 찾았거나 30초 넘게 못 읽었을 때만 등록한 배속 사진(1배속상태·2배속상태)으로 찾는다 (보조).
            if (!Prefs.speedLock(this) && now >= speedNextCheck) {
                speedNextCheck = now + SPEED_CHECK_MS
                if (now - speedSeenAt > SPEED_BUTTON_FRESH_MS) checkSpeed(scr, lobbyRg)
            }

            // ③ 보스 — 인식위치(전체보스 / 시공보스) 안에서만 찾는다. 지금 모드(태초/침공)의 보스 목록만 찾는다.
            //    위치가 없으면(가로 화면 등) 그 보스는 찾지 않는다. 전체 화면에서는 절대 보스를 찾지 않는다. (v3.7)
            val zoneCache = HashMap<String, Mat?>()
            fun zoneMatFor(zone: String): Mat? {
                if (!zoneCache.containsKey(zone)) {
                    zoneCache[zone] = WatchZones.rect(this, zone, scr.cols(), scr.rows())?.let { r ->
                        try { scr.submat(r).also { made.add(it) } } catch (_: Exception) { null }
                    }
                }
                return zoneCache[zone]
            }
            for (name in BossCatalog.watchList(session.mode)) {
                if (!running) break
                if (!session.shouldWatch(name, now)) continue
                val zm = zoneMatFor(WatchZones.zoneForBoss(name, session.mode)) ?: continue
                val tpl = templates.forBoss(name, session.mode) ?: continue
                if (detect(name, scr, tpl, now, listOf(zm))) {
                    // 한 바퀴에 여러 마리가 동시에 켜지면 안내가 겹치므로 하나만 처리한다
                    break
                }
            }
        } finally {
            for (m in made) { try { m.release() } catch (_: Exception) {} }
            scr.release()
            statBand?.let { try { it.release() } catch (_: Exception) {} }
            statBand = null
        }
    }

    // ── 인식위치 (v3.6) ──────────────────────────────────────────

    /** 비어 있으면 전체 화면 — 로비·배속 표시 전용. 보스에는 쓰지 않는다 */
    private val noZone: List<Mat> = emptyList()

    /** 구역 하나에서 찾은 결과 — 어느 구역이었는지 같이 기억한다 (윤곽선 검사가 같은 구역을 써야 해서) */
    private class ZoneHit(val out: MatchOutcome, val rg: Mat)

    private val zoneWarned = HashSet<String>()

    /**
     * 사진이 들어가는 구역만 고른다.
     *   • rg 가 비어 있으면 전체 화면 (로비·배속)
     *   • 보스는 사진이 구역보다 크면 찾을 수 없다 → 빈 목록 (전체 화면으로 대신 찾지 않는다)
     */
    // ── v6.1 가로 화면 · 4K 크기 맞춤 ─────────────────────────────
    //  앱에 들어 있는 기기 사진(templates_phone · templates_mumu · png 저장소에서 들어온 사진)과 숨은 기본 사진은
    //  세로 화면 · 게임이 화면 폭을 꽉 채운 상태에서 찍었다. 뮤뮤를 가로 화면(가운데 세로 게임 + 양옆 검은 띠)으로 쓰면
    //  게임이 그만큼 작게 보이므로 그 사진들만 게임 폭만큼 줄여서 비교한다. 이 기기에서 직접 등록한 사진은 그대로.
    //  (시험: 가로 1080p 0.69 → 0.90, 가로 4K 0.69 → 0.93 · 세로 4K 는 짧은 변 1080 기준으로 맞춰서 원래대로 0.95)

    /** 세로에서 찍은 사진 크기 맞춤 배율 (세로 화면 = 1) */
    private var portraitK = 1.0

    private fun portraitScale(scr: Mat): Double {
        val w = scr.cols(); val h = scr.rows()
        if (w <= h) return 1.0
        val a = Bus.gameArea ?: return 1.0
        val gameW = (a[1] - a[0]) * w / downscale
        return (gameW / REF_SHORT_SIDE).coerceIn(0.4, 1.0)
    }

    /** 그 사진을 비교할 때 쓰는 축소 배율 — 앱에 들어 있는 세로 사진이면 가로 화면 크기 맞춤까지 */
    private fun dsFor(fileName: String?): Double {
        if (fileName == null || portraitK >= 0.999) return downscale
        val portraitShot = templates.isBuiltin(fileName) ||
                (templates.isDeviceBundled(fileName) && !templates.isUser(fileName))
        return if (portraitShot) downscale * portraitK else downscale
    }

    private fun fitting(rg: List<Mat>, scr: Mat, tpl: Mat, ds: Double = downscale): List<Mat> {
        if (rg.isEmpty()) return listOf(scr)
        val w = tpl.cols() * ds
        val h = tpl.rows() * ds
        val ok = rg.filter { it.cols() >= w && it.rows() >= h }
        if (ok.isNotEmpty()) return ok
        val k = "${tpl.cols()}x${tpl.rows()}"
        if (zoneWarned.add(k)) {
            Bus.log("⚠️ [인식위치] 지정한 위치가 보스 사진(${tpl.cols()}×${tpl.rows()})보다 작아서 인식하지 못합니다. " +
                    "[보스설정 → 인식위치] 에서 네모를 조금 더 크게 잡아 주세요.")
        }
        return emptyList()
    }

    /** 구역들에서 각각 찾아 가장 높은 점수를 돌려준다 (구역이 비어 있으면 전체 화면, 맞는 구역이 없으면 '못 찾음') */
    private fun searchIn(rg: List<Mat>, scr: Mat, tpl: Mat, ds: Double = downscale, find: (Mat) -> MatchOutcome): ZoneHit {
        var best: ZoneHit? = null
        for (m in fitting(rg, scr, tpl, ds)) {
            val o = find(m)
            if (best == null || o.score > best.out.score) best = ZoneHit(o, m)
        }
        return best ?: ZoneHit(MatchOutcome.NONE, rg.firstOrNull() ?: scr)
    }

    /**
     * 로비 화면 3종을 찾는다. (PC monitor 의 로비 인식과 같다)
     *
     *   태초로비 → 태초 모드로 바꾸고 초기화
     *   침공로비 → 침공 모드로 바꾸고 초기화
     *   공통로비 → 모드는 그대로, 초기화만 (로비까지 안 가고 '다시하기'를 누르는 화면)
     *
     * @return 로비가 보였으면 true (이번 프레임은 보스 검사를 건너뛴다)
     */
    private var graceLogged = false

    /** 로비 후보 — 연달아 보여야 진짜 로비로 본다 (한 번 반짝 맞은 것으로 보스를 지우지 않게) */
    private var lobbyCandidate: String? = null
    private var lobbyCandHits = 0

    /** 로비 오인식 확인용 화면 저장 간격 */
    private var lastLobbyShotAt = 0L

    /** 로비 사진 한 종류의 최고 점수 (기준을 넘은 사진만, 없으면 null) */
    private data class LobbyHit(val lobby: String, val mode: GameMode?, val score: Double, val file: String)

    private fun scoreLobby(scr: Mat, lobby: String, lobbyMode: GameMode?, rg: List<Mat>): LobbyHit? {
        var hit: LobbyHit? = null
        for (fn in templates.lobbyShots(lobby)) {
            // 내 사진은 '새로 등록/기본 사진' 설정과 상관없이 항상 쓴다
            val t = (if (templates.isUser(fn)) templates.get(fn) else templates.getUsable(fn)) ?: continue
            // 이 기기에서 찍은 로비 사진은 높은 기준, PC 사진은 기준값 + 윤곽선 검사
            val phone = templates.isPhoneShot(fn)
            val th = if (phone) PcDefaults.LOBBY_THRESHOLD_PHONE else PcDefaults.LOBBY_THRESHOLD
            val ds = dsFor(fn)
            val zh = searchIn(rg, scr, t, ds) { matcher.multiScale(it, t, th, downscale = ds) }
            val r = zh.out
            if (r.score < th) continue
            if (!phone && matcher.verifyEdge(zh.rg, t, r.x, r.y, r.w, r.h) < PcDefaults.LOBBY_MIN_EDGE) continue
            // 첫 번째로 넘은 사진에서 멈추지 않고, 그 로비 사진들 중 가장 높은 점수를 쓴다
            if (hit == null || r.score > hit.score) hit = LobbyHit(lobby, lobbyMode, r.score, fn)
        }
        return hit
    }

    // ── v5.9: 기본 로비 알아보기 (2순위) ──
    private val lobbyFallback by lazy { LobbyFallback(this) }
    /** 다음에 기본 로비 알아보기를 할 시각 — 게임 중에는 3초에 한 번만 (발열 줄이기) */
    private var fallbackNextAt = 0L
    /** 지난번 기본 로비 알아보기가 로비를 찾았는지 — 찾았으면 매번 다시 본다 (연달아 맞아야 로비로 보니까) */
    private var fallbackLastHit = false
    private var fallbackLogged = false

    /**
     * 등록한 로비 사진으로 태초/침공 로비를 못 찾았을 때 쓰는 2순위 (v5.9).
     * 화면 가운데 띠의 '마계 포탈'(침공) / '고대 사원'(태초) 글자, 안 되면 랭킹 깃발 모양으로 알아본다.
     */
    private fun fallbackLobby(scr: Mat, now: Long): LobbyHit? {
        if (!fallbackLastHit && now < fallbackNextAt) return null
        fallbackNextAt = now + FALLBACK_GAP_MS
        val area = if (scr.cols() > scr.rows()) Bus.gameArea else null
        val r = try { lobbyFallback.detect(scr, area) } catch (e: Throwable) {
            Log.w(TAG, "기본 로비 알아보기 실패", e); null
        }
        fallbackLastHit = r != null
        if (r == null) return null
        val lobby = if (r.mode == GameMode.INVASION) PcDefaults.LOBBY_INVASION else PcDefaults.LOBBY_NORMAL
        if (!fallbackLogged) {
            fallbackLogged = true
            Bus.log("🧩 [기본 로비 알아보기] 등록한 로비 사진 대신 화면의 ${if (r.mode == GameMode.INVASION) "'마계 포탈'" else "'고대 사원'"} " +
                    "${r.cue}로 ${lobby}를 알아봤습니다. (정확도 ${pct(r.score)} · 다른 로비 ${pct(r.otherScore)})")
        }
        return LobbyHit(lobby, r.mode, r.score, "기본 로비 ${r.cue}.png")
    }

    /** 마지막 로비 판정 로그 시각 (같은 내용이 계속 쌓이지 않게) */
    private var lastLobbyAmbigLog = 0L

    // ── 결제 앱 보호: 한동안 인식이 없으면 감시를 멈춘다 (v3.2) ──
    //  화면 공유 중이면 삼성페이·은행 앱 같은 보안 앱이 결제를 막는다. 게임을 안 하는 동안에는 공유를 끊는다.
    /** 게임이 보인다고 볼 수 있는 마지막 시각 — 로비·보스가 인식됐거나 사용자가 버튼을 눌렀을 때 */
    @Volatile private var lastActiveAt = 0L

    private val idleTicker = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            // 자르기 화면을 보는 중에는 쉬는 것이 아니다
            if (Bus.cropVisible || Bus.zoneEditing) lastActiveAt = now
            Pool.sessionBeat(this@CaptureService)   // 운영 시간 기록 (10분마다 서버로)
            val min = Prefs.idleStopMin(this@CaptureService)
            if (min > 0 && now - lastActiveAt >= min * 60_000L) {
                autoStop("${min}분 동안 인식이 없어 감시를 멈췄습니다.",
                    "${min}분 동안 로비·보스가 인식되지 않아 감시를 멈췄습니다. " +
                            "(결제 앱 등이 화면 공유 때문에 막히지 않게) 게임을 다시 하려면 [보스설정 → 시작]")
                return
            }
            handlerOn().postDelayed(this, IDLE_TICK_MS)
        }
    }

    /** 시작할 때: 인식위치 등록 상태를 알리고, 지금 모드에 꼭 필요한 위치가 없으면 크게 알린다 */
    private fun logZones() {
        Bus.log("📐 [인식위치] ${WatchZones.summary(this)}  (기본 = 이 기기 기본 위치 사용 중 · 보스는 이 안에서만, 로비·배속은 전체 화면에서 찾습니다)")
        // v5.0: 가로 화면이면 세로 게임 화면부터 찾아 본 다음(첫 화면 분석 때) 위치가 없는지 알린다
        resetGameArea()
    }

    // ── 가로 화면 속 세로 게임 화면 (v5.0) ─────────────────────────

    private var areaCheckAt = 0L
    private var areaSeenAt = 0L
    private var areaStartAt = 0L
    /** 시작 직후 '인식위치 없음' 안내를 세로 게임 화면 찾기가 끝난 뒤로 미루는 중 */
    private var areaPending = false

    private fun resetGameArea() {
        Bus.gameArea = null
        areaCheckAt = 0L; areaSeenAt = 0L
        areaStartAt = System.currentTimeMillis()
        areaPending = true
    }

    /**
     * 가로 화면(w > h)일 때 양옆 검은 띠를 빼고 세로 게임 화면이 있는 가로 범위를 찾아 Bus.gameArea 에 둔다.
     * 뮤뮤플레이어를 가로로 켜 둔 상태에서도 '세로 기준' 기본 인식위치·보스 사진 줄 자리를 쓰기 위한 것이다.
     * 사용자가 저장해 둔 가로 위치는 그대로 우선한다 (WatchZones.effective).
     */
    private fun updateGameArea(scr: Mat, now: Long) {
        val w = scr.cols()
        val h = scr.rows()
        if (w <= h) {
            if (Bus.gameArea != null) { Bus.gameArea = null; Bus.settingsChanged() }
            if (areaPending) { areaPending = false; warnMissingZones(true) }
            return
        }
        if (now < areaCheckAt) return
        areaCheckAt = now + AREA_CHECK_MS
        val cols = CvOps.columnBright(scr)
        val found = if (cols != null) GameArea.findPortrait(cols, h) else null
        val old = Bus.gameArea
        if (found != null) {
            areaSeenAt = now
            val l = found[0].toFloat() / w
            val r = found[1].toFloat() / w
            // 조금씩 흔들리는 것은 무시한다 (기본 위치가 계속 바뀌지 않게)
            if (old == null || kotlin.math.abs(old[0] - l) > 0.015f || kotlin.math.abs(old[1] - r) > 0.015f) {
                Bus.gameArea = floatArrayOf(l, r)
                Bus.log("🧭 [가로 화면] 세로 게임 화면을 찾았습니다. (화면 가로 ${(l * 100).toInt()}% ~ ${(r * 100).toInt()}%) " +
                        "세로 기준 기본 인식위치를 이 안에 맞춰 씁니다. (저장해 둔 위치가 있으면 그대로 씁니다)")
                Bus.settingsChanged()
            }
            if (areaPending) { areaPending = false; warnMissingZones(true) }
        } else {
            if (old != null && now - areaSeenAt > AREA_KEEP_MS) {
                Bus.gameArea = null
                Bus.log("🧭 [가로 화면] 세로 게임 화면(양옆 검은 띠)이 더는 보이지 않아 가로 전체 화면 기준으로 돌아갑니다.")
                Bus.settingsChanged()
            }
            if (areaPending && Bus.gameArea == null && now - areaStartAt >= AREA_WAIT_MS) {
                areaPending = false
                warnMissingZones(true)
            }
        }
    }

    private fun warnMissingZones(notify: Boolean) {
        val miss = WatchZones.missingFor(this, session.mode)
        if (miss.isEmpty()) return
        Bus.log("⚠️ [인식위치 없음] ${session.mode.label} 모드에 필요한 ${miss.joinToString(", ")} 위치가 이 화면 방향에는 없어서 " +
                "그 보스는 인식하지 않습니다. (가로 화면은 [보스설정 → 인식위치] 에서 한 번 저장해야 합니다. 세로 게임 화면이 가로 화면 가운데에 검은 띠와 함께 보이면 자동으로 찾아 기본 위치를 씁니다)")
        if (notify) Bus.notice("${miss.joinToString("·")} 인식위치가 없어 보스를 찾지 않습니다.")
    }

    /** 자동으로 감시를 멈춘다 — 게임 위 [보스설정] 버튼은 남겨 두어 [시작] 으로 다시 켤 수 있다 */
    private fun autoStop(short: String, why: String) {
        if (!running) return
        Bus.log("💤 [자동 멈춤] $why")
        // 멈추면 서비스가 끝나므로 안내를 먼저 띄운다 (게임 위 [보스설정] 은 남는다)
        Bus.notice(short)
        stopEverything(keepOverlay = true)
    }

    /**
     * 마지막으로 안내한 로비와 시각 — 같은 로비 안내가 반복되지 않게 (v3.2)
     * v3.4: 로비를 잠깐 나갔다 와도(탭만 열고 돌아오기 등) 같은 로비면 다시 안내하지 않는다.
     *       다른 로비를 다녀왔거나, 그 사이에 보스가 인식됐다면(activate 에서 비움) 다시 안내한다.
     */
    private var lastNoticeLobby: String? = null
    private var lastNoticeAt = 0L

    private fun checkLobby(scr: Mat, now: Long, rg: List<Mat>): Boolean {
        // ── v2.0: 로비 3종을 모두 재고, 가장 높은 것을 고른다 ──
        // 예전에는 태초로비 → 침공로비 순서로 '먼저 기준을 넘은 것' 을 골랐다.
        // 핸드폰 태초로비와 침공로비 화면은 배치가 똑같고 색만 달라서(인식은 회색조)
        // 태초로비 사진이 침공로비 화면에도 75~78% 로 맞는다 (기준 72%).
        // 그래서 침공로비에서 화면이 조금씩 움직일 때마다 태초/침공이 번갈아 골라져
        // "태초모드 > 침공모드 전환" 이 계속 반복됐다.
        var hits = listOfNotNull(
            scoreLobby(scr, PcDefaults.LOBBY_NORMAL, GameMode.NORMAL, rg),
            scoreLobby(scr, PcDefaults.LOBBY_INVASION, GameMode.INVASION, rg),
            scoreLobby(scr, PcDefaults.LOBBY_COMMON, null, rg)
        )
        // v5.9: 등록한 로비 사진으로 태초/침공 로비를 못 찾았거나 둘이 애매하면, 기본 로비 알아보기(2순위)로 정한다
        //     ('마계 포탈' / '고대 사원' 띠 글자 · 랭킹 깃발 — 앱 안에 숨겨 둔 사진, 사진 등록 화면에는 안 보임)
        val modeHits = hits.filter { it.mode != null }
        val ambiguous = modeHits.size >= 2 &&
            kotlin.math.abs(modeHits[0].score - modeHits[1].score) < PcDefaults.LOBBY_MODE_MARGIN
        if (modeHits.isEmpty() || ambiguous) {
            fallbackLobby(scr, now)?.let { hits = listOf(it) }
        }
        val top = hits.maxByOrNull { it.score }
        if (top != null) {
            val lobby = top.lobby
            var lobbyMode = top.mode
            val best = top.score
            val bestFile = top.file

            // 태초로비·침공로비가 둘 다 맞았는데 점수 차이가 작으면 어느 쪽인지 믿지 않는다
            // → 로비로는 보되(보스 초기화는 함), 모드는 바꾸지 않는다
            var lobbyAmbiguous = false
            if (lobbyMode != null) {
                val other = hits.firstOrNull { it.mode != null && it.mode != lobbyMode }
                if (other != null && best - other.score < PcDefaults.LOBBY_MODE_MARGIN) {
                    if (now - lastLobbyAmbigLog > 10_000) {
                        lastLobbyAmbigLog = now
                        Bus.log("🤔 [로비 판정 보류] 태초로비 ${pct(hits.first { it.mode == GameMode.NORMAL }.score)} · " +
                                "침공로비 ${pct(hits.first { it.mode == GameMode.INVASION }.score)} — " +
                                "차이가 ${pct(PcDefaults.LOBBY_MODE_MARGIN)} 보다 작아 모드는 그대로 둡니다. " +
                                "(그 기기에서 로비 사진을 직접 등록하면 확실해집니다)")
                    }
                    lobbyMode = null
                    lobbyAmbiguous = true
                }
            }

            // 연달아 보여야 로비 — 한 번만 맞은 것은 아직 믿지 않는다
            // 후보는 '어떤 모드의 로비인지' 로 센다 (보류된 판정은 모드 없음으로 센다)
            val candKey = lobbyMode?.key ?: "keep"
            if (lobbyCandidate == candKey) lobbyCandHits++ else { lobbyCandidate = candKey; lobbyCandHits = 1 }
            if (!inLobby && lobbyCandHits < PcDefaults.LOBBY_CONFIRM_HITS) return false
            // 이미 로비에 있는 동안 모드를 바꾸려면 더 여러 번 연달아 같은 쪽이 나와야 한다
            if (lobbyMode != null && lobbyMode != session.mode && lobbyCandHits < PcDefaults.LOBBY_MODE_SWITCH_HITS) {
                lobbyMode = null
            }

            val label = PcDefaults.lobbyLabel(lobby)
            val oldMode = session.mode
            val newMode = lobbyMode ?: session.mode
            val modeChanged = newMode != session.mode
            if (modeChanged) {
                session.mode = newMode
                streak.clear()
                Prefs.setMode(this, newMode.key)
                Bus.mode = newMode
                updateNotification("감시 중 · ${newMode.label} (${PcDefaults.speedLabel(newMode, Prefs.speedLock(this))})")
                warnMissingZones(false)
            }
            // 로비가 자동으로 인식되면 [보스리셋] 과 같은 형식의 안내를 띄운다 (v3.2)
            //   "태초로비 입니다." / "침공로비 입니다." / "공통로비 입니다."  — 보스가 없어도 알린다
            //   (모드 전환 글자는 따로 띄우지 않는다. 판정이 애매하면(보류) 안내하지 않는다)
            if (!lobbyAmbiguous && (lobby != lastNoticeLobby || modeChanged) &&
                now - lastNoticeAt >= LOBBY_NOTICE_GAP_MS) {
                lastNoticeLobby = lobby; lastNoticeAt = now
                Bus.notice("${if (lobby == PcDefaults.LOBBY_COMMON) "공통로비" else lobby} 입니다.")
            }
            lastActiveAt = now
            // 자르기 화면에서 막 돌아온 직후(15초)에는 로비가 잠깐 보여도 보스를 지우지 않는다
            // (게임이 다시 접속하면서 로비를 잠깐 보여 주는 경우가 있어서)
            if (session.activationOrder.isNotEmpty() && now - Bus.cropClosedAt < CROP_GRACE_MS) {
                if (!graceLogged) {
                    graceLogged = true
                    Bus.log("🛡 캡처 화면에서 돌아오는 중이라 로비가 보여도 보스 사진을 그대로 둡니다.")
                }
                return true
            }
            graceLogged = false
            if (session.activationOrder.isNotEmpty()) {
                Bus.log((if (top.mode == null)
                    "🏁 [$label(공통로비) 인식 → ${newMode.label} 모드 유지] 보스 사진을 초기화합니다."
                else if (lobbyMode == null)
                    "🏠 [로비 인식 → ${newMode.label} 모드 유지(판정 보류)] 보스 사진을 초기화합니다."
                else
                    "🏠 [$lobby 귀환 → ${newMode.label} 모드] 보스 사진을 초기화합니다.") +
                        " (사진 '${bestFile.removeSuffix(".png")}', 정확도 ${pct(best)}, " +
                        "보스 ${session.activationOrder.size}마리였음)")
                saveLobbyShot(scr, bestFile, now)
                endGame()
                lobbyQuietUntil = now + LOBBY_QUIET_MS
            } else if (modeChanged) {
                Bus.log("🏠 [$lobby 인식] ${newMode.label} 모드로 바꿨습니다.")
                Bus.onState(session, seq)
            }
            return true
        }
        lobbyCandidate = null; lobbyCandHits = 0
        return false
    }

    /**
     * 게임 중 로비로 인식해서 보스를 지웠을 때, 그 순간 화면을 사진첩에 남긴다.
     * (사진첩 › 운빨보스알림 › 원본화면 › 로비인식_…) — 오인식이면 어떤 사진이 문제인지 바로 알 수 있다.
     */
    private fun saveLobbyShot(scr: Mat, file: String, now: Long) {
        if (now - lastLobbyShotAt < 20_000) return
        lastLobbyShotAt = now
        try {
            val bmp = Bitmap.createBitmap(scr.cols(), scr.rows(), Bitmap.Config.ARGB_8888)
            org.opencv.android.Utils.matToBitmap(scr, bmp)
            Thread {
                Backup.saveFullScreen(this, bmp, "로비인식_${file.removeSuffix(".png")}")
                bmp.recycle()
            }.start()
        } catch (e: Exception) {
            Log.w(TAG, "로비 화면 저장 실패", e)
        }
    }

    /** 1배속/2배속 표시를 읽는다 (PC monitor 의 배속 인식과 같은 판정) */
    private fun checkSpeed(scr: Mat, rg: List<Mat>) {
        val inv = session.mode == GameMode.INVASION
        fun pick(n: String): String =
            if (inv && templates.get("침공_$n.png") != null) "침공_$n.png" else "$n.png"
        val f2 = pick("2배속상태"); val f1 = pick("1배속상태")
        val t2 = templates.get(f2)
        val t1 = templates.get(f1)
        val th = PcDefaults.SPEED_THRESHOLD
        val d2 = dsFor(f2); val d1 = dsFor(f1)
        val s2 = t2?.let { t -> searchIn(rg, scr, t, d2) { matcher.multiScale(it, t, th, downscale = d2) }.out.score } ?: 0.0
        val s1 = t1?.let { t -> searchIn(rg, scr, t, d1) { matcher.multiScale(it, t, th, downscale = d1) }.out.score } ?: 0.0
        val newSpeed = when {
            s2 >= th && s1 >= th -> when {
                s2 - s1 >= PcDefaults.SPEED_MARGIN -> 2
                s1 - s2 >= PcDefaults.SPEED_MARGIN -> 1
                else -> currentSpeed
            }
            s2 >= th -> 2
            s1 >= th -> 1
            else -> currentSpeed
        }
        if (newSpeed != currentSpeed) {
            applySpeed(newSpeed, if (newSpeed == 2) "등록 사진 · 2x ${pct(s2)} / 1x ${pct(s1)}"
                                 else "등록 사진 · 1x ${pct(s1)} / 2x ${pct(s2)}")
        }
    }

    /** 배속을 바꾸고 알린다 (등록 사진으로 찾았을 때 — 지금부터 새 배속) */
    private fun applySpeed(newSpeed: Int, how: String) {
        synchronized(warns) { currentSpeed = newSpeed }
        speedTiming.force(newSpeed, SystemClock.elapsedRealtime())
        lastAutoSpeed = newSpeed
        Bus.speed = newSpeed
        Bus.settingsChanged()
        Bus.log(if (newSpeed == 2) "⏩ [게임 속도 감지] 2배속 ($how)" else "▶️ [게임 속도 감지] 1배속 ($how)")
    }

    /**
     * 배속을 바꾸고, 실제로 바뀐 시각(ch.at)부터 새 배속으로 흘렀던 것처럼 경보 타이머를 고친다 (v5.7).
     *   예) 2배속 → 1배속을 0.3초 늦게 알았으면, 그 0.3초 동안 2배로 흐른 만큼(0.3초)을 빼 준다.
     *   예) 1배속 → 2배속이면 늦게 안 만큼을 더해 준다 (이미 시간이 지났으면 다음 틱에 바로 경보).
     */
    private fun applySpeedAt(ch: SpeedTiming.Change, how: String) {
        val now = SystemClock.elapsedRealtime()
        var fixed = 0
        var maxFix = 0.0
        synchronized(warns) {
            if (!Prefs.speedLock(this)) {
                for (w in warns) {
                    val add = SpeedTiming.correction(ch, w.startT, w.lastT)
                    if (add != 0.0) { w.progress += add; fixed++; if (kotlin.math.abs(add) > kotlin.math.abs(maxFix)) maxFix = add }
                }
            }
            currentSpeed = ch.speed
            publishWarnRings()   // v5.9: 회전 스타일 가운데 원 테두리도 고친 시간으로
        }
        lastAutoSpeed = ch.speed
        Bus.speed = ch.speed
        Bus.settingsChanged()
        val late = if (ch.at > 0L) " · 실제로 바뀐 때 ${"%.1f".format((now - ch.at) / 1000.0)}초 전" else " · 판 처음부터"
        val fix = if (fixed > 0) " · 경보 타이머 ${fixed}개를 ${if (maxFix > 0) "+" else ""}${"%.1f".format(maxFix)}초 보정" else ""
        Bus.log((if (ch.speed == 2) "⏩ [게임 속도 감지] 2배속 ($how" else "▶️ [게임 속도 감지] 1배속 ($how") + late + fix + ")")
    }

    /**
     * v5.6: 능력치 띠에서 배속 버튼(▶x2) 색을 읽는다.
     *   초록 = 2배속, 회색 = 1배속. 룰렛·창에 가려지면 '모름' → 마지막으로 확인한 배속 그대로.
     *   같은 결과가 2번(약 2초) 연달아 나오면 바꾼다.
     */
    private fun readSpeed(band: Mat, now: Long) {
        var reader = speedReader
        if (reader == null) {
            if (speedReaderTried) return
            speedReaderTried = true
            reader = SpeedReader.load { p -> try { assets.open(p).use { it.readBytes() } } catch (_: Exception) { null } }
            if (reader == null) { Bus.log("⚠️ [배속] 배속 버튼 인식 자료를 불러오지 못해 등록 사진으로만 찾습니다."); return }
            speedReader = reader
        }
        val got = reader.read(band, statBandScale, statReader?.lockedFactor)
        val lf = reader.lockedFactor
        if (lf != speedLockLogged) {
            speedLockLogged = lf
            if (lf != null && statFrameH > 0) {
                val frac = (statBandY0 + reader.lastCenterY) * 100 / statFrameH
                Bus.log("⏩ [배속] 배속 버튼(▶x2)을 찾았습니다 — 화면 세로 약 ${frac}% 자리 · 버튼 색(초록=2배속, 회색=1배속)으로 자동으로 읽습니다")
            }
        }
        onSpeedRead(got, reader)
    }

    /** v5.7: 버튼 둘레만 잘라 온 그림으로 빨리 읽는다 (0.25초마다) */
    private fun readSpeedRoi(roi: Mat) {
        val reader = speedReader ?: return
        val got = reader.readRoi(roi, speedRoiOffX, speedRoiOffY, statBandScale)
        onSpeedRead(got, reader)
    }

    /** 읽은 결과로 배속을 정한다 (바뀐 시각까지 추정) */
    private fun onSpeedRead(got: Int, reader: SpeedReader) {
        if (got == 0) return
        speedSeenAt = System.currentTimeMillis()
        // 지금 배속과 같으면 '확인' 만 (speedTiming 이 마지막으로 본 시각을 기억)
        if (speedTiming.current != currentSpeed) speedTiming.force(currentSpeed, SystemClock.elapsedRealtime())
        val ch = speedTiming.feed(got, reader.lastSweepFrac, SystemClock.elapsedRealtime())
        if (ch == null) { if (got == currentSpeed) lastAutoSpeed = got; return }
        applySpeedAt(ch, (if (ch.speed == 2) "버튼 초록" else "버튼 회색") + if (ch.bySweep) " · 누른 그림자로 시각 계산" else "")
    }

    /**
     * 보스 한 마리를 찾는다.
     *
     * ① 기본 멀티스케일 매칭
     * ② (근접 구간이면) 보충 크기 검사
     * ③ (근접 구간이면) 보조 스샷
     * ④ (근접 구간이면) 타일 분할 투표 — 네임텍 가려짐 구제
     * ⑤ 깐깐 검사 대상이면 PSR · 윤곽선 · 연속프레임 확인
     *
     * @return 활성화되었으면 true
     */
    private fun detect(name: String, scr: Mat, tpl: Mat, now: Long, rg: List<Mat>): Boolean {
        // PC 사진을 쓸 때는 PC판 기준값(대부분 60%)을,
        // 폰에서 새로 등록한 사진만 쓸 때는 폰판 기준값(72%)을 쓴다.
        // 폰 사진은 크기가 정확히 맞아서 높은 기준으로도 잘 잡히고, 엉뚱한 곳(로비 그림 등)에 덜 걸린다.
        // v3.2: 기본(PC) 사진을 쓰는 보스는 PC 기준값, 내가 등록한 사진·이 기기 기본 사진은 폰 기준값
        //       (단 '기본 사진 그대로' 를 골랐으면 예전처럼 전부 PC 기준값)
        val usedFile = templates.forBossFile(name, session.mode)
        val pcStyle = Prefs.usePcTemplates(this) || usedFile == null || !templates.isPhoneShot(usedFile)
        val th0 = if (pcStyle)
            BossCatalog.threshold(name, session.mode, PcDefaults.thresholds(session.mode, Prefs.thresholds(this)))
        else BossCatalog.threshold(name, session.mode, Prefs.thresholds(this))
        val strict = BossCatalog.isStrict(name, Prefs.strictBosses(this))
        // 핸드폰 전용 오인식 방지 (양술사) — 뮤뮤(x86)는 해당 없음
        val guard = isPhoneDevice && name in BossCatalog.PHONE_GUARD
        val th = if (guard) max(th0, BossCatalog.PHONE_GUARD_MIN_PCT / 100.0) else th0

        // 발열 줄이기: 이 기기에서 직접 등록한 사진은 크기가 거의 같으므로 크기 비교를 3단계만 한다
        val scales = if (Prefs.powerSave(this) && templates.bossFileIsUser(name, session.mode))
            NARROW_SCALES else BossCatalog.SCALES
        // v6.1: 앱에 들어 있는 세로 사진이면 가로 화면 크기 맞춤까지
        val ds0 = dsFor(usedFile)
        // v3.5: 감시 구역이 있으면 그 안에서만 찾는다 (rgn = 가장 잘 맞은 구역 — 윤곽선·조각 검사도 그 구역에서)
        val first = searchIn(rg, scr, tpl, ds0) { matcher.multiScale(it, tpl, th, scales = scales, downscale = ds0) }
        var out = first.out
        var rgn = first.rg
        var ok = out.score >= th
        var tileEdge = -1.0

        val inBand = !ok && out.score >= th - BossCatalog.RESCUE_BAND
        if (inBand) {
            // ② 보충 크기
            val rz = searchIn(rg, scr, tpl, ds0) { matcher.rescueScales(it, tpl, th, ds0) }
            if (rz.out.score > out.score) { out = rz.out; rgn = rz.rg }
            ok = out.score >= th
            if (ok) Bus.log("🔎 [구제 인식] $name — 보충 크기 검사로 찾았습니다. " +
                    "(정확도 ${pct(out.score)})")

        }

        // ③ 보조 사진 — 이 기기에서 찍은 보조 사진은 기본 사진 점수와 상관없이 항상 본다
        //    (PC 기본 사진이 폰 화면에서 낮게 나와도 내가 등록한 사진으로 잡히게)
        //    PC 보조 사진은 예전처럼 구제 구간에서만 본다
        if (!ok) {
            for (fn in templates.extraShots(name, session.mode)) {
                val phone = templates.isPhoneShot(fn)
                if (!phone && !inBand) continue
                val ex = templates.get(fn) ?: continue
                // 숨은 기본 사진은 다른 기기에서 찍은 사진이라 발열 줄이기여도 크기를 넓게 본다
                val sc = if (phone && !templates.isBuiltin(fn) && Prefs.powerSave(this)) NARROW_SCALES else BossCatalog.SCALES
                val dsx = dsFor(fn)
                val ez = searchIn(rg, scr, ex, dsx) { matcher.multiScale(it, ex, th, scales = sc, downscale = dsx) }
                if (ez.out.score > out.score) { out = ez.out; rgn = ez.rg }
                if (out.score >= th) {
                    ok = true
                    Bus.log("🖼 [보조 사진 인식] $name — '${fn.removePrefix(TemplateStore.BUILTIN_PREFIX).removeSuffix(".png")}' 로 찾았습니다. " +
                            "(정확도 ${pct(out.score)})")
                    break
                }
            }
        }

        if (inBand) {
            // ④ 타일 분할 투표 (마지막 수단, 쿨다운으로 비용 상한)
            if (!ok && Prefs.tileMinAgree(this) > 0 && session.canTileVote(name, now)) {
                session.markTileVote(name, now)
                val tv = matcher.tileVote(rgn, tpl, scale = out.scale, downscale = ds0)
                if (tv.agree >= Prefs.tileMinAgree(this) && tv.score >= Prefs.tileMinScore(this)) {
                    // 타일구제는 깐깐 검사 대상이 아니어도 윤곽선 검증을 통과해야 한다
                    val need = max(BossCatalog.MIN_EDGE_SCORE, BossCatalog.TILE_RESCUE_MIN_EDGE)
                    val ev = matcher.verifyEdge(rgn, tpl, tv.x, tv.y, tv.w, tv.h)
                    if (ev >= need) {
                        Bus.log("🧩 [가려짐 구제] $name — 네임텍 등으로 일부가 가려진 것 같습니다. " +
                                "조각 검사로 찾았습니다. (기본 ${pct(out.score)} → " +
                                "조각평균 ${pct(tv.score)}, 같은 자리 동의 ${tv.agree}/" +
                                "${BossCatalog.TILE_ROWS * BossCatalog.TILE_COLS}조각, " +
                                "윤곽선 ${pct(ev)})")
                        out = MatchOutcome(max(out.score, th), BossCatalog.MIN_PSR,
                            tv.x, tv.y, tv.w, tv.h, out.scale)
                        tileEdge = ev
                        ok = true
                    }
                }
            }
        }

        if (!ok) {
            streak.remove(name)
            return false
        }

        // ⑤ 깐깐 검사 (폰 오인식 방지 대상은 PSR 없이 윤곽선 + 연속프레임만)
        if (strict || guard) {
            if (strict && out.psr < BossCatalog.MIN_PSR) { streak.remove(name); return false }
            if (tileEdge < 0) {
                val ev = matcher.verifyEdge(rgn, tpl, out.x, out.y, out.w, out.h)
                val need = if (guard) max(BossCatalog.MIN_EDGE_SCORE, BossCatalog.PHONE_GUARD_MIN_EDGE)
                           else BossCatalog.MIN_EDGE_SCORE
                if (ev < need) {
                    streak.remove(name)
                    if (guard && now - lastGuardLogAt >= 30_000L) {
                        lastGuardLogAt = now
                        Bus.log("🛡 [$name 오인식 차단] 정확도 ${pct(out.score)} 였지만 윤곽선 ${pct(ev)} 로 " +
                                "모양이 달라 무시했습니다. (기준 ${pct(need)})")
                    }
                    return false
                }
            }
            val n = (streak[name] ?: 0) + 1
            streak[name] = n
            if (n < BossCatalog.CONFIRM_FRAMES) return false
        }
        streak.remove(name)
        rememberShot(name, scr, out.score)
        return activate(name, out.score, auto = true)
    }

    // ── 오인식 신고 / 수동 모드 전환 (v3.0) ─────────────────────────

    /** 보스가 인식된 그 순간의 화면(흑백 PNG) — [오인식] 을 누르면 이 화면을 깃허브로 보낸다 */
    private class Shot(val png: ByteArray, val score: Double)
    private val lastShots = LinkedHashMap<String, Shot>()

    private fun rememberShot(name: String, scr: Mat, score: Double) {
        try {
            val buf = org.opencv.core.MatOfByte()
            val ok = org.opencv.imgcodecs.Imgcodecs.imencode(".png", scr, buf)
            if (ok) {
                lastShots.remove(name)
                lastShots[name] = Shot(buf.toArray(), score)
                // 최근 4장만 둔다 (메모리)
                while (lastShots.size > 4) lastShots.remove(lastShots.keys.first())
            }
            buf.release()
        } catch (e: Throwable) {
            Log.w(TAG, "인식 화면 보관 실패", e)
        }
    }

    /**
     * [태초/침공] 모드를 손으로 바꾼다. (v3.1 — 보스 사진은 초기화하지 않고 모드만 바꾼다)
     * 로비 화면을 못 알아봤을 때를 위한 것으로, 자동 인식(로비 → 모드 전환)과 같이
     * 모드·알림·감시 대상(태초/침공 보스 목록)을 바꾼다.
     */
    private fun toggleModeByHand() {
        val old = session.mode
        val newMode = if (old == GameMode.NORMAL) GameMode.INVASION else GameMode.NORMAL
        session.mode = newMode
        streak.clear()
        Prefs.setMode(this, newMode.key)
        Bus.mode = newMode
        updateNotification("감시 중 · ${newMode.label} (${PcDefaults.speedLabel(newMode, Prefs.speedLock(this))})")
        Bus.log("🔁 [수동 전환] ${old.label}모드 > ${newMode.label}모드로 바꿨습니다. (보스 사진은 그대로)")
        warnMissingZones(false)
        Bus.notice("${newMode.label}모드로 바꿨습니다.")
        lastActiveAt = System.currentTimeMillis()
        Bus.onState(session, seq)
    }

    /**
     * [오인식] 방금 인식된 보스가 잘못 잡힌 것일 때 —
     *   ① 그 보스를 목록에서 지우고(60초 동안 다시 안 잡음) ② 인식된 순간의 화면을 사진첩에 남기고
     *   ③ 깃허브 열쇠가 있으면 png 저장소 misfire/ 폴더로 올린다. (어떤 사진이 문제인지 나중에 확인용)
     */
    private fun reportMisfire() {
        val name = session.activationOrder.lastOrNull()
        if (name == null) {
            Bus.notice("신고할 보스가 없습니다."); return
        }
        val mode = session.mode
        val shot = lastShots.remove(name)
        session.undoLast(System.currentTimeMillis(), MISFIRE_COOLDOWN_SEC)
        revertOwnAppearance(name)
        streak.remove(name)
        remainSeq++
        Bus.onState(session, seq)

        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.KOREA).format(Date())
        val pctInt = shot?.let { (it.score * 100).toInt() } ?: 0
        val fileName = "${name}_${mode.label}_${pctInt}_$stamp.png"
        val sent = shot != null && GitHubSync.active(this)
        Bus.log("🚩 [오인식 신고] '$name' (${mode.label}) 를 지웠습니다. " +
                (if (shot == null) "(인식 순간 화면이 없어 사진은 남기지 못했습니다)"
                 else if (sent) "화면을 깃허브 misfire/${GitHubSync.folder()} 폴더로 보냅니다."
                 else "깃허브 열쇠가 없어 화면은 사진첩에만 남깁니다.") +
                " ${MISFIRE_COOLDOWN_SEC.toInt()}초 동안은 이 보스를 다시 잡지 않습니다.")
        Bus.notice("'$name' 오인식으로 지웠습니다." + if (sent) " (사진 전송)" else "")
        lastActiveAt = System.currentTimeMillis()
        if (shot != null) {
            Thread {
                try {
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(shot.png, 0, shot.png.size)
                    if (bmp != null) {
                        Backup.saveFullScreen(this, bmp, "오인식_${name}")
                        bmp.recycle()
                    }
                } catch (_: Throwable) {}
            }.start()
            if (sent) GitHubSync.uploadMisfire(this, fileName, shot.png)
        }
    }

    // ── 보스 활성화 / 안내 ────────────────────────────────────────

    fun activate(name: String, score: Double, auto: Boolean): Boolean {
        if (!session.activate(name, auto)) return false
        lastActiveAt = System.currentTimeMillis()
        lastNoticeLobby = null   // v3.4: 보스를 인식했으니, 다음에 로비가 보이면 다시 안내한다

        val special = BossCatalog.isSpecial(name)
        // 침공 히든보스 — 80R 침공특수보스를 일찍 잡고 내 필드로 돌아가면 나온다 (마릿수에 넣지 않음, v2.3)
        val invHidden = BossCatalog.isInvasionHidden(name, session.mode)
        val tag = when {
            special -> "침공특수보스"
            invHidden -> "침공 히든보스"
            else -> "${session.mainCount() * 10}라운드"
        }
        Bus.log("🎯 [$tag] $name 인식 (정확도 ${pct(score)})")
        if (auto) recordOwnAppearance(name)   // v4.2: 자동 인식만 내 통계에 쌓는다 (PC판과 같음)
        Bus.onState(session, seq)
        speaker.sayBoss(name)
        scheduleWarning(name, session.mode)
        lastFoundAt = System.currentTimeMillis()

        // 침공특수보스 2종이 모이면 80R 확정 — 확률이 아니라 소거법이라 100%다
        val target = session.tryDeduce80R()
        if (target != null) {
            val cond = session.cond80R
            Bus.log("🎯 [80R 확정] 침공특수보스 2종이 인식되어 남은 1종으로 확정했습니다 → '$target'")
            val (msg, used) = Predictor.message(
                target, session.activationOrder.toSet(), cond,
                PcDefaults.condTexts(Prefs.condTexts(this)),
                PcDefaults.baseTexts(Prefs.baseTexts(this))
            )
            if (msg != null) {
                val delay = Prefs.announceDelayMs(this)
                handlerOn().postDelayed({
                    if (used != null) {
                        Bus.log("🔊 [80R 안내] (${Predictor.COND_LABEL[used] ?: used} → 조건 멘트) \"$msg\"")
                    } else {
                        Bus.log("🔊 [80R 안내] \"$msg\"")
                    }
                    speaker.say(msg)
                }, delay)
            }
        }

        // 과거와 같은 순서인지 — 같으면 80R 메인보스를 미리 알려준다
        if (!special && !invHidden) {
            checkSequenceMatch()
            checkRemainingFour()
            checkNormal80R()
            check80Arrival()
        }
        return true
    }

    /**
     * 태초에서 태초 전용 보스(나하투·반파이어·블랑카) 2마리가 확인되면(= 60R 보스) 5초 뒤에
     * 남은 1마리를 80R 보스로 확정해 사진(침공 4마리 창 자리·크기)을 3초 띄우고 음성으로 알려 준다. (v4.1, 판당 1회)
     *   예) "80라운드 보스 블랑카입니다" (나하투일 때만 "80라운드 나하투 로카 또는 우치 준비하세요")
     */
    private fun checkNormal80R() {
        if (session.mode != GameMode.NORMAL) return
        if (!Prefs.normal80Enabled(this)) return
        if (session.normal80Announced) return
        val target = Predictor.normal80R(session.activationOrder, session.mainCount()) ?: return
        session.normal80Announced = true
        val gen = gameGen
        val mine = ++remainSeq
        Bus.log("⏳ [태초 80R] 태초 전용 보스 2마리가 확인되어 남은 1마리 '$target' 를 5초 뒤에 알려 줍니다.")
        handlerOn().postDelayed({
            // 그 사이 판이 끝났거나, 보스를 되돌렸거나, 80R 보스가 이미 인식됐으면 알리지 않는다
            if (gen != gameGen || mine != remainSeq) return@postDelayed
            if (session.isActive(target)) return@postDelayed
            if (Predictor.normal80R(session.activationOrder, session.mainCount()) != target) return@postDelayed
            Bus.log("🎯 [태초 80R 확정] 80라운드 보스는 '$target' 입니다.")
            Bus.showRemaining(listOf(target), NORMAL80_SHOW_MS, sticky = true)
            // v5.8: 회전 스타일 — 가운데 큰 원 바로 아래에 80R 확정 보스
            Bus.setWheel80(target, true)
            // 기본: 나하투만 대비 멘트, 나머지는 '80라운드 보스 ○○입니다' — [보스별 음성 · 멘트 바꾸기] 에서 바꿀 수 있다
            // v4.8: 안내 방식(mp3 / 내장 TTS)에 따라 저장된 mp3 또는 TTS 로 알린다
            speaker.sayNormal80(target)
        }, NORMAL80_DELAY_MS)
    }

    /**
     * 침공에서 남은 메인보스 후보가 4마리가 되면(= 70R 보스가 나온 직후) 80R 예상 보스를
     * 화면(사진 4장)과 음성으로 알려 준다. PC판 미출현 팝업과 같은 기준이다. (판당 1회)
     *   예) "80라운드 예상보스는 그런트, 샤먼, 매지션, 사신이 남아 있습니다"
     */
    /** 예약된 안내를 구분하는 번호 — 되돌리기·재예약 때 올려서 먼저 걸어 둔 안내를 취소한다 */
    private var remainSeq = 0

    // ── 통계 자동 동기화 (v4.2) ──
    /** 감시 중에는 3분마다 PC·폰·뮤뮤 통계를 맞춘다 */
    private val SYNC_TICK_MS = 3 * 60_000L
    private val syncTick = object : Runnable {
        override fun run() {
            StatsSync.syncAsync(this@CaptureService)
            handlerOn().postDelayed(this, SYNC_TICK_MS)
        }
    }

    /** 내가 직접 쌓은 통계에 더한 기록 — 되돌리기 때 그대로 빼기 위해 남겨 둔다 */
    private class Rec(val inv: Boolean, val name: String, val slot: Int, val mainSlot: Int?)
    private val recLog = ArrayList<Rec>()

    /** 자동 인식된 보스를 내 통계에 더한다 (PC판 record_boss_appearance 와 같은 기준) */
    private fun recordOwnAppearance(name: String) {
        val inv = session.mode == GameMode.INVASION
        val slot = session.activationOrder.size
        val mainSlot = if (BossCatalog.isSpecial(name)) null
        else session.activationOrder.count { !BossCatalog.isSpecial(it) }
        StatsRepo.addAppearance(this, inv, name, slot, mainSlot)
        recLog.add(Rec(inv, name, slot, mainSlot))
    }

    /** 되돌리기·오인식 신고로 지운 보스를 내 통계에서도 뺀다 */
    private fun revertOwnAppearance(name: String) {
        val i = recLog.indexOfLast { it.name == name }
        if (i < 0) return
        val r = recLog.removeAt(i)
        StatsRepo.revertAppearance(this, r.inv, r.name, r.slot, r.mainSlot)
    }

    private val NORMAL80_DELAY_MS = 5000L
    private val NORMAL80_SHOW_MS = 3000L

    private fun checkRemainingFour() {
        if (!Prefs.remainEnabled(this)) return
        if (session.remainAnnounced) return
        val rem = Predictor.remainingToAnnounce(session.activationOrder, session.mode) ?: return
        session.remainAnnounced = true
        val gen = gameGen
        val mine = ++remainSeq
        val delayMs = Prefs.remainDelaySec(this) * 1000L
        // v4.2: 알려 주기 전 대기 시간 동안 PC·폰·뮤뮤 통계를 최신으로 맞춘다
        StatsSync.syncAsync(this, minGapMs = 5000L)
        Bus.log("⏳ [80R 예상보스] 남은 후보 ${rem.size}마리(${rem.joinToString(", ")}) — " +
                "${delayMs / 1000}초 뒤에 알려 줍니다.")
        handlerOn().postDelayed({
            // 그 사이 판이 끝났거나(초기화), 보스를 되돌려 후보가 달라졌으면 알리지 않는다
            if (gen != gameGen || mine != remainSeq) return@postDelayed
            val now = Predictor.remainingToAnnounce(session.activationOrder, session.mode)
                ?: return@postDelayed
            // v3.8: 누적 기록(과거 판들)으로 남은 후보끼리의 확률을 계산한다 — 이름은 확률 높은 순으로 읽고,
            //       가장 높은 보스와 확률도 함께 알려 준다. (기록이 없으면 이름만)
            val slot = session.mainCount() + 1
            // v4.2: PC·폰·뮤뮤가 쌓은 통계를 합친 침공 통계로 계산한다 (앱이 직접 쌓은 판도 들어 있다)
            val inv = StatsRepo.merged(this).invasion
            val chances = Predictor.remainingChances(now, seq.games, slot, inv)
            Bus.log("🔮 [80R 예상보스] 남은 후보: ${now.joinToString(", ")}")
            Bus.log("📊 [80R 확률] " +
                    (if (chances.basis == Predictor.BASIS_STATS) "합산 통계 침공 ${inv.games}판 기준 — "
                    else "누적 ${seq.games.size}판 기준 — ") + Predictor.chanceLog(chances))
            Bus.showRemaining(now, Prefs.remainShowSec(this) * 1000L)
            // v5.8: 회전 스타일 — 가운데 큰 원 바로 아래에 가장 확률이 높은 80R 예상보스 (기록이 없어 확률을 모르면 띄우지 않는다)
            Bus.setWheel80(if (chances.hasData) chances.list.firstOrNull()?.name else null, false)
            // v4.7: 저장된 보스 mp3 를 이어 붙여 알려 준다 (퍼센트는 말하지 않음) — 조각이 없으면 TTS
            speaker.sayRemaining(chances)
        }, delayMs)
    }

    /**
     * 지금까지의 순서가 과거 판과 길게 일치하면 알려준다. (판당 1회)
     *
     * 기준 길이는 기록량에 따라 자동으로 올라간다. 기록이 쌓일수록 우연한 일치가
     * 늘어나기 때문이다. (50판이면 6칸, 300판이면 8칸)
     */
    private fun checkSequenceMatch() {
        if (session.mode != GameMode.INVASION) return
        if (session.seqMatchAnnounced) return
        val cur = session.mainOrder()
        val need = seq.minMatchLen()
        if (cur.size < need) return
        val (k, rows, dist) = seq.findMatches(cur, need)
        if (k < need || dist.isEmpty()) return
        val top = dist.maxByOrNull { it.value } ?: return
        val total = dist.values.sum()
        val conf = top.value * 100.0 / total
        if (conf < SeqStore.MATCH_MIN_CONF) return

        session.seqMatchAnnounced = true
        val chance = seq.expectedCollisions(k)
        Bus.log("🔮 [순서 일치 발견] 이번 판의 앞 ${k}마리 순서가 과거 ${rows.size}판과 같습니다. " +
                "그 판들의 80라운드 보스는 '${top.key}' (${top.value}/$total, ${conf.toInt()}%) 였습니다. " +
                "→ 패턴이 반복된다면 이번 80R도 '${top.key}' 일 가능성이 높습니다. " +
                "(무작위라면 이런 일치가 생길 기대 ${"%.3f".format(chance)}회)")
        Bus.onPredict(top.key, conf)
        if (conf >= 100.0 && k >= 5) {
            speaker.say("과거와 같은 순서입니다. 80라운드는 ${top.key} 예상")
        }
    }

    private fun undoLast() {
        val name = session.undoLast(System.currentTimeMillis()) ?: run {
            Bus.log("↩️ 되돌릴 보스가 없습니다."); return
        }
        streak.remove(name)
        revertOwnAppearance(name)
        remainSeq++   // 예약돼 있던 남은 보스 안내 취소
        Bus.log("↩️ [되돌리기] '$name' 을 목록에서 제거했습니다. " +
                "(5초 동안 다시 인식하지 않습니다)")
        Bus.onState(session, seq)
    }

    // ── 위험 경보 ────────────────────────────────────────────────

    /**
     * 보스가 인식되면 경보 타이머를 건다. (PC schedule_warning 과 같은 계산)
     *
     * 설정한 시간은 '게임 안 시간'이다. 실제로는 배속만큼 빨리 흐른다.
     *   • 배속 고정(기본): 태초는 항상 2배속, 침공은 앞 30% 만 2배속이고 나머지는 1배속
     *   • 배속 자동 인식: 화면에서 읽은 배속 (v5.6: 배속 버튼 색 · 태초도 1배속이면 1배속으로 계산)
     * 보스가 되돌리기·초기화로 사라지면 타이머도 취소된다.
     */
    private fun scheduleWarning(name: String, mode: GameMode) {
        if (!Prefs.warningEnabled(this) || !Prefs.voiceEnabled(this)) return
        val base = Prefs.warnDelay(this, mode, name).toDouble()
        val locked = Prefs.speedLock(this)
        val expect = if (locked) {
            if (mode == GameMode.INVASION) {
                val er = PcDefaults.INVASION_EARLY_2X_PCT / 100.0
                base * er / 2.0 + base * (1 - er)
            } else base / 2.0
        } else base / max(1, currentSpeed)
        Bus.log("⏳ [$name] (${mode.label}) 위험 경보 타이머 — 목표 ${base.toInt()}초 / " +
                "${if (locked) PcDefaults.speedLabel(mode, true) else "배속 자동 · 지금 ${currentSpeed}배속"} → 약 ${expect.toInt()}초 뒤 알림")
        synchronized(warns) {
            warns.removeAll { it.boss == name }
            warns.add(Warn(name, mode, base, gameGen))
            warnFired.remove(name)
            publishWarnRings()
        }
        if (!warnTickerPosted) {
            warnTickerPosted = true
            handlerOn().postDelayed(warnTicker, WARN_TICK_MS)
        }
    }

    /**
     * 지금 그 경보 타이머가 흐르는 빠르기 (게임 시간 / 실제 시간).
     *   배속 고정: 태초 2배 · 침공은 앞 일부만 2배, 나머지 1배 · 배속 자동: 화면에서 읽은 배속
     */
    private fun warnSpeed(w: Warn, locked: Boolean): Int = if (locked) {
        if (w.mode == GameMode.INVASION) {
            val early = w.base * PcDefaults.INVASION_EARLY_2X_PCT / 100.0
            if (w.progress < early) 2 else 1
        } else 2
    } else {
        max(1, currentSpeed)   // v5.6: 태초도 1배속으로 할 수 있어서 화면에서 읽은 배속 그대로
    }

    /**
     * v5.9: 경보 타이머 상태를 화면에 알린다 — 회전 스타일 가운데 원 테두리가 이것으로 줄어든다.
     * warns 를 잠근 채로 부른다.
     */
    private fun publishWarnRings() {
        val now = SystemClock.elapsedRealtime()
        val locked = Prefs.speedLock(this)
        val m = HashMap<String, Bus.WarnRing>()
        for (n in warnFired) m[n] = Bus.WarnRing(1.0, 1.0, now, 1, true)
        for (w in warns) {
            if (w.gen != gameGen) continue
            m[w.boss] = Bus.WarnRing(w.base, w.progress, w.lastT, warnSpeed(w, locked), false)
        }
        Bus.warnRings = m
    }

    private val warnTicker = object : Runnable {
        override fun run() {
            warnTickerPosted = false
            val now = SystemClock.elapsedRealtime()
            val locked = Prefs.speedLock(this@CaptureService)
            synchronized(warns) {
            val iter = warns.iterator()
            while (iter.hasNext()) {
                val w = iter.next()
                if (w.gen != gameGen || !session.isActive(w.boss)) {
                    if (w.gen == gameGen) Bus.log("🛑 [${w.boss}] 목록에서 빠져 경보 타이머를 취소했습니다.")
                    iter.remove(); continue
                }
                val speed = warnSpeed(w, locked)
                val elapsed = (now - w.lastT) / 1000.0
                w.lastT = now
                w.progress += elapsed * speed
                if (w.progress >= w.base) {
                    iter.remove()
                    warnFired.add(w.boss)
                    val what = speaker.playWarning(w.boss)
                    Bus.log("🚨 [${w.boss}] (${w.mode.label}) 위험 경보! " +
                            (what ?: "(경보음·경보 멘트가 없어 소리 없이 넘어갑니다)"))
                }
            }
            publishWarnRings()
            }
            if (warns.isNotEmpty() && running) {
                warnTickerPosted = true
                handlerOn().postDelayed(this, WARN_TICK_MS)
            }
        }
    }

    // ── 능력치 알림 (v5.3) ──────────────────────────────────────────

    /** 능력치 띠를 잘라 둘 차례면, 화면 한 장(RGBA)에서 아래쪽 띠만 색 그대로 원래 크기로 잘라 둔다 */
    private fun grabStatBand(buffer: java.nio.ByteBuffer, w: Int, h: Int, rowStride: Int) {
        statBand?.let { try { it.release() } catch (_: Exception) {} }
        statBand = null
        speedRoi?.let { try { it.release() } catch (_: Exception) {} }
        speedRoi = null
        val now = System.currentTimeMillis()
        // v5.6: 배속 자동 인식(배속 고정 끔)도 이 띠에서 배속 버튼을 읽는다
        val wantStat = Prefs.statEnabled(this)
        val wantSpeed = !Prefs.speedLock(this)
        if ((!wantStat && !wantSpeed) || inLobby || Bus.cropVisible || Bus.zoneEditing) return
        if (now < statNextAt) {
            // v5.7: 배속 버튼 자리를 찾았으면 그 둘레만 0.25초마다 읽는다 (누른 것을 빨리 알아채려고)
            if (wantSpeed && now >= speedFastAt) {
                speedFastAt = now + SPEED_FAST_MS
                grabSpeedRoi(buffer, w, h, rowStride)
            }
            return
        }
        statNextAt = now + STAT_READ_MS
        speedFastAt = now + SPEED_FAST_MS
        try {
            // 세로 게임 화면의 가로 범위 — 가로 화면이면 그 안의 세로 게임 화면(양옆 검은 띠 안쪽)
            var gx0 = 0; var gx1 = w
            if (w > h) {
                val a = Bus.gameArea ?: return
                gx0 = (a[0] * w).toInt(); gx1 = (a[1] * w).toInt()
            }
            val gw = gx1 - gx0
            if (gw < 200) return
            val y0 = (h * StatReader.BAND_TOP).toInt()
            val y1 = (h * StatReader.BAND_BOTTOM).toInt()
            statBand = StatReader.bandFromRgba(buffer, w, h, rowStride, gx0, gx1, y0, y1)
            statBandScale = gw / StatReader.REF_W
            statBandY0 = y0; statFrameH = h
            statBandX0 = gx0; statFrameW = w
            val key = w.toLong() * 100000L + h + gx0.toLong() * 10_000_000_000L
            if (key != statFrameKey) { statFrameKey = key; statReader?.resetSearch(); statLockLogged = null; speedReader?.resetSearch(); speedLockLogged = null }
        } catch (e: Throwable) {
            statBand = null
            Log.w(TAG, "능력치 띠 자르기 실패", e)
        }
    }

    /** v5.7: 배속 버튼 둘레만 잘라 둔다 (띠를 자를 때와 같은 화면 크기일 때만) */
    private fun grabSpeedRoi(buffer: java.nio.ByteBuffer, w: Int, h: Int, rowStride: Int) {
        val reader = speedReader ?: return
        if (w != statFrameW || h != statFrameH) return
        val rr = reader.roiRect(statBandScale) ?: return
        try {
            val fx0 = max(0, statBandX0 + rr.x); val fy0 = max(0, statBandY0 + rr.y)
            val fx1 = min(w, statBandX0 + rr.x + rr.width); val fy1 = min(h, statBandY0 + rr.y + rr.height)
            if (fx1 - fx0 < 16 || fy1 - fy0 < 16) return
            speedRoi = StatReader.bandFromRgba(buffer, w, h, rowStride, fx0, fx1, fy0, fy1)
            speedRoiOffX = fx0 - statBandX0; speedRoiOffY = fy0 - statBandY0
        } catch (e: Throwable) {
            speedRoi = null
            Log.w(TAG, "배속 버튼 둘레 자르기 실패", e)
        }
    }

    /** 잘라 둔 띠로 능력치(켜져 있으면)와 배속 버튼(배속 자동 인식이면)을 읽는다 */
    private fun processStats(now: Long) {
        speedRoi?.let { roi ->
            speedRoi = null
            try { if (!Prefs.speedLock(this)) readSpeedRoi(roi) } catch (e: Throwable) { Log.w(TAG, "배속 버튼 읽기 실패", e) }
            finally { try { roi.release() } catch (_: Exception) {} }
        }
        val band = statBand ?: return
        statBand = null
        try {
            if (Prefs.statEnabled(this)) readStats(band, now)
            if (!Prefs.speedLock(this)) {
                try { readSpeed(band, now) } catch (e: Throwable) { Log.w(TAG, "배속 버튼 읽기 실패", e) }
            }
        } finally {
            try { band.release() } catch (_: Exception) {}
        }
    }

    /** 능력치 줄을 읽고, 구간이 바뀌었으면 소리로 알린다 */
    private fun readStats(band: Mat, now: Long) {
        try {
            var reader = statReader
            if (reader == null) {
                if (statReaderTried) return
                statReaderTried = true
                reader = StatReader.load { p -> try { assets.open(p).use { it.readBytes() } } catch (_: Exception) { null } }
                if (reader == null) {
                    if (!statWarned) { statWarned = true; Bus.log("⚠️ [능력치] 인식 자료를 불러오지 못해 능력치 알림을 쉽니다.") }
                    return
                }
                statReader = reader
            }
            val texts = reader.read(band, statBandScale)
            // v5.4: 능력치 줄을 찾아 크기를 고정했으면 한 번 알린다 (핸드폰·태블릿에서 어디서 찾았는지 확인용)
            val lf = reader.lockedFactor
            if (lf != statLockLogged) {
                statLockLogged = lf
                if (lf != null && statFrameH > 0) {
                    val frac = (statBandY0 + reader.lastRowY) * 100 / statFrameH
                    Bus.log("📊 [능력치] 능력치 줄을 찾았습니다 — 화면 세로 약 ${frac}% 자리, 아이콘 크기 ${(lf * 100).toInt()}% (자동)")
                }
            }
            // v6.0: 능력치 줄 자리 — 능력치 숫자 상자의 처음 자리로 쓴다
            reader.lastRowBox?.let { b ->
                if (statFrameW > 0 && statFrameH > 0) {
                    val f = floatArrayOf((statBandX0 + b[0]).toFloat() / statFrameW, (statBandY0 + b[1]).toFloat() / statFrameH,
                        (statBandX0 + b[2]).toFloat() / statFrameW, (statBandY0 + b[3]).toFloat() / statFrameH)
                    val old = Bus.statRow
                    if (old == null || (0..3).any { kotlin.math.abs(old[it] - f[it]) > 0.01f }) Bus.statRow = f
                }
            }
            var changed = false
            for (st in StatTiers.ALL) {
                val v = StatTiers.parse(st, texts[st.key])
                val crash = if (st == StatTiers.ATK && Prefs.statCrashOn(this)) Prefs.statCrashDrop(this) else 0
                val r = statTrackers[st.key]?.feed(
                    v, now, Prefs.statTiers(this, st),
                    { t -> Prefs.statTierOn(this, st, t) },
                    downAlso = Prefs.statDownAlso(this),
                    crashDrop = crash
                ) ?: continue
                if (r.changed) changed = true
                r.crashDrop?.let { drop ->
                    Bus.log("💥 [공증 터짐] 공증이 ${drop}% 떨어졌습니다. (기준 ${crash}% · 지금 ${v}%)")
                    speaker.sayStatCrash()
                    Bus.statCrash()
                    // v6.0: 같은 자리에 빨간 숫자 (떨어진 만큼)
                    Bus.statPop(st.key, "-${drop}%", StatPopView.KIND_RED)
                }
                r.sayTier?.let { tier ->
                    if (Prefs.statVoiceOn(this, st)) {
                        Bus.log("📊 [${st.label}] ${v}${if (st.pct) "%" else ""} → ${st.label}$tier 구간")
                        speaker.sayStatTier(st, tier)
                        // v6.0: 지금 읽은 숫자를 한 번 띄운다 (목표에 닿았으면 금색)
                        val now2 = statTrackers[st.key]?.value ?: v
                        if (now2 != null) Bus.statPop(st.key, "$now2${if (st.pct) "%" else ""}",
                            if (StatTiers.reachedGoal(now2, Prefs.statGoal(this, st))) StatPopView.KIND_GOLD else StatPopView.KIND_WHITE)
                    }
                }
            }
            if (changed) {
                val m = HashMap<String, Int>()
                for ((k, t) in statTrackers) t.value?.let { m[k] = it }
                Bus.updateStats(m)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "능력치 읽기 실패", e)
        }
    }

    /** 침공 80R 보스(메인 8번째)가 인식되면 그때의 능력치를 기억해 둔다 (판당 1회, v5.5) */
    private fun check80Arrival() {
        if (stat80 != null || !Prefs.statEnabled(this)) return
        if (session.mode != GameMode.INVASION || session.mainCount() < 8) return
        val m = HashMap<String, Int>()
        for ((k, t) in statTrackers) t.value?.let { m[k] = it }
        stat80 = m
        Bus.log("🏁 [80R 도착] " + StatTiers.arrivalText(m) + "  — 판이 끝나면 판 기록과 함께 남깁니다")
    }

    /** 판이 끝났을 때 · 로비 — 능력치를 처음부터 다시 */
    private fun resetStats() {
        for (t in statTrackers.values) t.reset()
        Bus.clearStats()
    }

    /** 판이 끝났을 때 — 순서를 기록하고 초기화한다 */
    private fun endGame() {
        // v4.2: 자동 인식이 있었던 판은 내 통계의 판수·진행 깊이에 더한다 (PC판 record_game_played 와 같은 기준)
        if (session.autoRecognized.isNotEmpty() && session.activationOrder.isNotEmpty()) {
            val order = session.activationOrder
            StatsRepo.addGame(this, session.mode == GameMode.INVASION,
                order.size, order.count { !BossCatalog.isSpecial(it) })
        }
        recLog.clear()
        if (session.shouldRecord()) {
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA).format(Date())
            if (seqRepo.addGame(session.toRecord(ts))) {
                seq = seqRepo.load()
                val r = seq.games.last()
                Bus.log("🗂 [시퀀스 기록] 이번 판 순서를 저장했습니다. " +
                        "(메인 ${r.main.size}마리 / 특수 ${r.special.size}마리, " +
                        "누적 ${seq.games.size}판)")
                // v5.2: 이 판 기록을 서버 시트에 남긴다 (앱 종류 dev 로 표시, 합산 통계에는 안 넣음)
                // v5.5: 80R 보스까지 인식된 판이면 그때의 능력치도 함께
                // v5.6: 80R 전에 끝난 침공 판은 끝날 때의 마지막 능력치도 (80R 실패 판 비교용)
                val last = if (r.main.size < 8 && session.mode == GameMode.INVASION && Prefs.statEnabled(this)) {
                    val m = HashMap<String, Int>()
                    for ((k, t) in statTrackers) t.value?.let { m[k] = it }
                    m.takeIf { it.isNotEmpty() }
                } else null
                Pool.enqueueGame(this, r, if (r.main.size >= 8) stat80 else null, last)
            }
        }
        session.reset()
        resetStats()   // v5.3
        stat80 = null  // v5.5
        StatsSync.syncAsync(this, force = true)   // v4.2: 한 판이 끝났으니 내 통계를 올리고 다른 기기 통계를 받는다
        streak.clear()
        lastShots.clear()
        // 진행 중이던 경보 타이머·대기 중인 안내도 함께 비운다 (PC reset_game 과 같다)
        gameGen++
        synchronized(warns) { warns.clear(); warnFired.clear(); publishWarnRings() }
        speaker.clearQueue()
        currentSpeed = if (Prefs.speedLock(this)) 2 else lastAutoSpeed
        speedCand = 0; speedCandN = 0
        speedTiming.reset(currentSpeed)
        Bus.speed = currentSpeed
        Bus.onState(session, seq)
    }

    private fun pct(v: Double) = "%.1f%%".format(v * 100)

    /** 짧은 변을 1080 으로 맞추는 배율 */
    private fun refScale(w: Int, h: Int): Double = REF_SHORT_SIDE / min(w, h).toDouble()

    /**
     * 지금 화면 한 장을 컬러 사진으로 떠 온다 (보스 사진을 직접 잘라 등록할 때 쓴다).
     * 파일로 저장했다가 다시 읽으면 1초 가까이 걸려서, 메모리에 든 채로 자르기 화면에 넘긴다.
     */
    private fun grabSnapshot(plane: android.media.Image.Plane, width: Int, height: Int): Bitmap? {
        return try {
            val pixelStride = plane.pixelStride
            val rowPadding = plane.rowStride - pixelStride * width
            val buf = plane.buffer
            buf.rewind()
            val full = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(buf)
            if (rowPadding == 0) full
            else Bitmap.createBitmap(full, 0, 0, width, height).also { full.recycle() }
        } catch (e: Throwable) {
            Log.w(TAG, "캡처 실패", e); null
        }
    }

    // ── 알림 ──────────────────────────────────────────────────────

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CH_ID, "보스 감시",
                    NotificationManager.IMPORTANCE_LOW).apply {
                    description = "화면을 감시하며 보스를 찾습니다"
                }
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val undo = PendingIntent.getService(
            this, 2, Intent(this, CaptureService::class.java).setAction(ACTION_UNDO),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CH_ID)
            .setContentTitle("운빨보스알림")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "되돌리기", undo).build())
            .addAction(Notification.Action.Builder(null, "멈춤", stop).build())
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIF_ID, buildNotification(text))
        } catch (_: Exception) {
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (instance === this) instance = null
        pendingSnap?.let { cb -> pendingSnap = null; cb(null) }
        running = false
        try { handler?.removeCallbacks(syncTick) } catch (_: Exception) {}
        try { speaker.release() } catch (_: Exception) {}
        try { thread?.quitSafely() } catch (_: Exception) {}
        statReader = null   // (분석 스레드가 아직 쓰고 있을 수 있어 직접 풀지 않는다 — 메모리는 자동으로 정리됨)
        Bus.clearStats()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CaptureService"
        private const val CH_ID = "capture"
        private const val NOTIF_ID = 1001

        const val ACTION_START = "tv.gapja.monitor.START"
        const val ACTION_STOP = "tv.gapja.monitor.STOP"
        /** 능력치 줄을 읽는 간격 (v5.3) */
        private const val STAT_READ_MS = 1000L

        const val ACTION_UNDO = "tv.gapja.monitor.UNDO"
        const val ACTION_RESET = "tv.gapja.monitor.RESET"
        const val ACTION_MODE = "tv.gapja.monitor.MODE"
        /** [보스설정 → 태초/침공] 모드를 손으로 바꾼다 (로비 인식이 안 됐을 때) */
        const val ACTION_TOGGLE_MODE = "tv.gapja.monitor.TOGGLE_MODE"
        /** [보스설정 → 오인식] 방금 인식된 보스를 지우고 그 순간 화면을 깃허브로 보낸다 */
        const val ACTION_MISFIRE = "tv.gapja.monitor.MISFIRE"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val EXTRA_MODE = "mode"
        const val EXTRA_DOWNSCALE = "downscale"
        const val EXTRA_INTERVAL = "interval"

        fun start(ctx: Context, code: Int, data: Intent, mode: GameMode,
                  downscale: Double, intervalMs: Long) {
            ctx.startForegroundService(
                Intent(ctx, CaptureService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_CODE, code)
                    .putExtra(EXTRA_DATA, data)
                    .putExtra(EXTRA_MODE, mode.key)
                    .putExtra(EXTRA_DOWNSCALE, downscale)
                    .putExtra(EXTRA_INTERVAL, intervalMs)
            )
        }

        /** 접근성 방식으로 시작 (확인창 없음) */
        fun startA11y(ctx: Context, mode: GameMode, downscale: Double, intervalMs: Long) {
            ctx.startForegroundService(
                Intent(ctx, CaptureService::class.java)
                    .setAction(ACTION_START_A11Y)
                    .putExtra(EXTRA_MODE, mode.key)
                    .putExtra(EXTRA_DOWNSCALE, downscale)
                    .putExtra(EXTRA_INTERVAL, intervalMs)
            )
        }

        const val ACTION_START_A11Y = "tv.gapja.monitor.START_A11Y"
        /** 접근성 방식 최소 간격 — 안드로이드 제한(약 333ms)보다 약간 넉넉히 */
        private const val A11Y_MIN_GAP_MS = 400L

        const val ACTION_EXIT = "tv.gapja.monitor.EXIT"
        const val ACTION_PAUSE = "tv.gapja.monitor.PAUSE"
        const val ACTION_RESUME = "tv.gapja.monitor.RESUME"
        /** 결제·금융 앱이 열렸다 — 접근성 서비스가 보낸다 */
        const val ACTION_SECURE_APP = "tv.gapja.monitor.SECURE_APP"
        const val EXTRA_PKG = "pkg"

        /** 자동 멈춤 검사 간격 */
        private const val IDLE_TICK_MS = 10_000L

        /** 같은 로비 안내를 이만큼은 건너뛴다 */
        private const val LOBBY_NOTICE_GAP_MS = 4_000L

        /** 자르기 화면을 닫은 뒤 로비 초기화를 미루는 시간 */
        private const val CROP_GRACE_MS = 15_000L

        /** 직접 등록한 사진용 좁은 크기 범위 (같은 기기·1080 기준이라 거의 1배) */
        private val NARROW_SCALES = doubleArrayOf(1.0, 0.93, 1.07)

        /** 로비가 이 시간 동안 안 보여야 로비를 벗어난 것으로 본다 */
        private const val LOBBY_EXIT_MS = 2500L

        /** 가로 화면 속 세로 게임 화면 검사 간격 / 못 찾아도 이전 값을 유지하는 시간 / 시작 후 기다리는 시간 (v5.0) */
        private const val AREA_CHECK_MS = 2000L
        private const val AREA_KEEP_MS = 20000L
        private const val AREA_WAIT_MS = 8000L

        /** 로비 검사 간격 (PC 는 0.5초마다) */
        private const val LOBBY_CHECK_MS = 600L
        /** v5.9: 기본 로비 알아보기 간격 (로비를 못 찾는 동안) */
        private const val FALLBACK_GAP_MS = 3000L
        /** 로비로 초기화한 뒤 쉬는 시간 (PC: 2초) */
        private const val LOBBY_QUIET_MS = 2000L

        /** [오인식] 으로 지운 보스를 다시 잡지 않는 시간(초) */
        private const val MISFIRE_COOLDOWN_SEC = 60.0
        /** 배속 검사 간격 */
        private const val SPEED_CHECK_MS = 600L
        /** 배속 버튼에서 이 시간 안에 읽었으면 등록 사진으로는 찾지 않는다 (v5.6) */
        private const val SPEED_BUTTON_FRESH_MS = 30_000L
        /** 배속 버튼 자리를 찾은 뒤 그 둘레만 읽는 간격 (v5.7) */
        private const val SPEED_FAST_MS = 250L
        /** 경보 타이머 간격 (PC: 0.5초) */
        private const val WARN_TICK_MS = 500L

        /**
         * 화면 공유 동의 창을 띄우는 Intent.
         *
         * Android 14부터는 동의 창에서 '앱 하나 공유 / 전체 화면 공유' 를 고르게 되어 있는데,
         * 이 앱은 게임 화면 전체를 봐야 하므로 '전체 화면' 으로 정해서 요청한다.
         * (고르는 단계 없이 [시작] 만 누르면 된다. 동의 창 자체는 OS 규칙이라 없앨 수 없다)
         */
        fun captureIntent(ctx: Context): Intent {
            val mgr = ctx.getSystemService(android.media.projection.MediaProjectionManager::class.java)
            return if (Build.VERSION.SDK_INT >= 34) {
                mgr.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                mgr.createScreenCaptureIntent()
            }
        }

        /** 지금 돌고 있는 서비스 (캡처 요청용) */
        @Volatile private var instance: CaptureService? = null

        /**
         * 다음 프레임을 사진으로 찍어 달라고 요청한다.
         * 감시 중이 아니면 바로 null 을 돌려준다.
         */
        /** 인식 기준 화면 크기 — 짧은 변 1080 (1080×1920 기준) */
        const val REF_SHORT_SIDE = 1080.0
        /** v6.1: 화면 공유로 받는 화면의 짧은 변 최대값 (4K 대응) */
        private const val CAPTURE_MAX_SHORT = 1440

        /** 서비스가 살아 있는지 */
        fun isAlive(): Boolean = instance != null

        /** v4.2: 동기화로 시퀀스 기록이 늘었으면 켜져 있는 감시가 새 기록을 쓰도록 다시 읽는다 */
        fun reloadSeqIfAlive() {
            val s = instance ?: return
            try { s.seq = s.seqRepo.load() } catch (_: Exception) {}
        }

        fun requestSnapshot(cb: (Bitmap?) -> Unit) {
            val s = instance
            if (s == null || !s.running) { cb(null); return }
            s.handlerOn().post { s.pendingSnapAt = System.currentTimeMillis(); s.pendingSnap = cb }
        }

        /**
         * 돌고 있는 서비스에 명령을 보낸다.
         *
         * ⚠️ 서비스가 안 돌고 있을 때 보내면 안 된다. 그러면 서비스가 새로 켜지면서
         *    onCreate 에서 startForeground(mediaProjection) 를 부르는데, 화면 공유 동의가
         *    없으면 Android 14부터 앱이 죽는다. (모드·되돌리기 버튼을 시작 전에 누를 때)
         */
        fun send(ctx: Context, action: String, mode: GameMode? = null, pkg: String? = null) {
            if (instance == null) return
            val i = Intent(ctx, CaptureService::class.java).setAction(action)
            if (mode != null) i.putExtra(EXTRA_MODE, mode.key)
            if (pkg != null) i.putExtra(EXTRA_PKG, pkg)
            try { ctx.startService(i) } catch (_: Exception) {}
        }
    }
}
