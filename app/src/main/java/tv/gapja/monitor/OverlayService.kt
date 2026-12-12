package tv.gapja.monitor

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import tv.gapja.monitor.core.BossCatalog
import tv.gapja.monitor.core.GameMode
import tv.gapja.monitor.core.StatTiers
import tv.gapja.monitor.core.WheelGeom
import tv.gapja.monitor.core.WheelPlan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 게임 화면 위에 보스 사진을 띄운다. (PC판 OBS 크로마키 창을 대신한다)
 *
 *   • 인식된 순서대로 동그란 보스 사진만 보이고, 주변은 투명해서 게임 화면이 그대로 보인다
 *   • 가로 / 세로 배치를 고를 수 있다
 *   • 보스가 늘어나면 사진을 자동으로 줄여서 정해 둔 길이 안에 전부 보이게 한다
 *   • 침공 특수보스 사진만 숨기거나, 보스 사진 전체를 숨길 수 있다 (음성은 그대로)
 *   • [위치조절] 을 누르면 사진 줄을 끌어서 옮기고, 테두리의 점 8개를 끌어서 크기를 바꾼다
 *     (줄바꿈 없이 전체 크기만 부드럽게 바뀐다 · 모서리 점은 비율을 지키며 키운다)
 *   • [보스캡처] 를 누르면 지금 게임 화면을 찍어서 보스 사진을 잘라 등록할 수 있다
 *   • 침공에서 70R 보스가 나와 남은 후보가 4마리가 되면 그 4마리를 사진으로 잠깐 보여 준다
 *     (크기·위치는 [위치조절] 에서 자유롭게 · 가로/세로/2×2 배치가 부드럽게 바뀐다)
 *   • [음성만] 을 누르면 보스 사진·예상보스 4마리 사진을 숨기고 음성으로만 알린다
 *     (누른 뒤에는 버튼이 [사진표시] 로 바뀌고, 다시 누르면 사진이 보인다)
 *   • [위치조절] 설정 창의 '보스흐림설정' 막대로 보스 사진이 보이는 정도(10~100%)를 바꾼다
 *   • [홈앱이동] 은 메인 화면(앱)으로 돌아간다
 *   • v5.8 보스 사진 스타일 두 가지 — 회전 스타일(지금 보스가 가운데 큰 원, 지난 보스는 위·아래로) /
 *     기존 스타일(사진 줄). [위치조절 → 세부설정] 또는 메인 화면에서 고른다.
 *
 * ⚠️ 사진 줄 터치 — 두 가지 중 고를 수 있다 (조절 메뉴 · 메인 화면)
 *    • 기본: 언제든 사진 줄을 손가락으로 끌어서 옮길 수 있다.
 *      대신 사진이 놓인 자리는 게임 터치가 막힌다. (사진 사이 빈칸 포함, 줄 크기만큼)
 *    • 터치 통과: 사진 줄이 터치를 받지 않아(FLAG_NOT_TOUCHABLE) 사진 위를 눌러도 게임이 눌린다.
 *      Android 12부터는 덮인 창의 불투명도가 0.8 이하여야 터치가 아래로 전달되므로
 *      이때는 창 투명도를 0.8 로 둔다. 위치는 [위치조절] 에서 옮긴다.
 *
 * ⚠️ '다른 앱 위에 표시' 권한이 필요하다. 없으면 조용히 아무것도 하지 않는다.
 */
class OverlayService : Service() {

    private var wm: WindowManager? = null
    private val main = Handler(Looper.getMainLooper())

    private var strip: BossStripView? = null
    private var stripLp: WindowManager.LayoutParams? = null

    private var chip: LinearLayout? = null
    private var chipLp: WindowManager.LayoutParams? = null

    private var panel: View? = null
    private var panelLp: WindowManager.LayoutParams? = null

    /** 남은 보스(80R 예상) 사진 창 */
    private var remain: RemainView? = null
    private var remainLp: WindowManager.LayoutParams? = null

    /** 능력치 창 (v5.3) — 방깍 · 공증 · 공속 · 마법회복 */
    private var statView: StatView? = null
    private var statLp: WindowManager.LayoutParams? = null

    private var editing = false

    /** 인식위치 조절 화면 (v3.6) — 전체 화면 크기의 투명 창 */
    private var zoneView: ZoneEditView? = null
    private var zoneLp: WindowManager.LayoutParams? = null
    /** 완료를 눌러 천천히 사라지는 중인지 */
    private var zoneFading = false
    private var menuZone: TextView? = null

    private val listener: () -> Unit = { render() }

    /** 뷰를 만들 때 쓰는 화면 — 게임이 다른 화면(뮤뮤 탭)에 있으면 그 화면용 */
    private var uiCtx: Context = this
    /** 접근성 창으로 띄우는 중인지 (다른 화면에도 띄울 수 있고, '다른 앱 위에 표시' 권한이 필요 없다) */
    private var useA11yWin = false
    /** 지금 오버레이가 붙어 있는 화면 번호 */
    private var shownDisplay = -1

    /** 창 붙이기에 실패했는지 (실패하면 다른 방법으로 다시 시도) */
    private var addFailed = false
    private var lastAddError = ""

    override fun onCreate() {
        super.onCreate()
        if (!Prefs.overlayEnabled(this)) { stopSelf(); return }
        // 알림창에서 위치·크기를 바꿔도 잠시 뒤 '설정백업' 에 자동으로 남긴다 (v4.6)
        Backup.watchSettings(this)
        Bus.zoneEditing = false
        if (!attachTo(Bus.gameDisplay)) {
            Bus.log("⚠️ 화면 위에 띄울 방법이 없습니다. 메인 화면에서 '접근성' 을 켜거나 " +
                    "'다른 앱 위에 표시' 를 허용해 주세요.")
            stopSelf(); return
        }
        Bus.addChangeListener(listener)
        Bus.onCropOpened = { hideLoading() }
        Bus.onNotice = { t -> showNotice(t) }
        // 게임이 다른 화면(뮤뮤 탭)으로 옮겨 가면 오버레이도 따라간다
        Bus.onGameDisplay = { d -> moveToDisplay(d) }
        // v6.0 능력치 숫자 알림
        Bus.onStatPop = { key, text, kind -> showStatPop(key, text, kind) }
        render()
    }

    /**
     * 어느 화면에 어떤 종류의 창으로 띄울지 정한다.
     *   • 접근성이 켜져 있으면: 접근성 창(TYPE_ACCESSIBILITY_OVERLAY) 으로 게임이 있는 화면에 띄운다.
     *     뮤뮤처럼 탭마다 화면이 따로인 환경에서도 게임 탭 위에 보인다.
     *   • 아니면: 일반 오버레이(다른 앱 위에 표시) 로 기본 화면에 띄운다.
     * @return 띄울 수 있으면 true
     */
    private fun pickWindowManager(display: Int, allowA11y: Boolean = true, allowAppOnDisplay: Boolean = true): Boolean {
        val svc = BossA11yService.instance
        if (allowA11y && svc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val dm = svc.getSystemService(android.hardware.display.DisplayManager::class.java)
                val disp = dm.getDisplay(display) ?: dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                val wctx = svc.createDisplayContext(disp)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
                uiCtx = wctx
                wm = wctx.getSystemService(WindowManager::class.java)
                useA11yWin = true
                shownDisplay = disp.displayId
                return true
            } catch (e: Exception) {
                Bus.log("⚠️ 화면 #$display 에 띄우지 못해 기본 화면에 띄웁니다. (${e.javaClass.simpleName})")
            }
        }
        if (!canDraw(this)) return false
        // 일반 오버레이를 게임 화면에 (접근성 창이 막혔을 때의 예비 방법)
        if (allowAppOnDisplay && display != android.view.Display.DEFAULT_DISPLAY &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val dm = getSystemService(android.hardware.display.DisplayManager::class.java)
                val disp = dm.getDisplay(display)
                if (disp != null) {
                    val wctx = createDisplayContext(disp)
                        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                    uiCtx = wctx
                    wm = wctx.getSystemService(WindowManager::class.java)
                    useA11yWin = false
                    shownDisplay = display
                    return true
                }
            } catch (_: Exception) {}
        }
        uiCtx = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        useA11yWin = false
        shownDisplay = android.view.Display.DEFAULT_DISPLAY
        return true
    }

    /**
     * 화면에 사진 줄·버튼을 붙인다. 안 되면 다음 방법으로 차례로 시도한다.
     *   ① 접근성 창 → 게임 화면   ② 일반 오버레이 → 게임 화면   ③ 일반 오버레이 → 기본 화면
     */
    private fun attachTo(display: Int): Boolean {
        val tries = listOf(
            Triple("접근성 창", true, true),
            Triple("일반 오버레이(게임 화면)", false, true),
            Triple("일반 오버레이(기본 화면)", false, false)
        )
        for ((name, a11y, appOnDisplay) in tries) {
            removeAllWindows()
            if (!pickWindowManager(display, allowA11y = a11y, allowAppOnDisplay = appOnDisplay)) continue
            addFailed = false; lastAddError = ""
            chipScaleApplied = -1
            buildStrip()
            buildChip()
            if (!addFailed) {
                Bus.overlayDisplay = shownDisplay
                if (display != android.view.Display.DEFAULT_DISPLAY || shownDisplay != display)
                    Bus.log("🪟 보스 사진·[보스설정] → 화면 #$shownDisplay ($name)" +
                            if (shownDisplay != display) " — 게임 화면 #$display 에는 붙지 않았습니다" else "")
                render()
                return true
            }
            Bus.log("⚠️ [$name] 화면 #$shownDisplay 에 붙이기 실패: $lastAddError")
        }
        return false
    }

    /** 붙어 있는 창을 모두 뗀다 */
    private fun removeAllWindows() {
        if (zoneView != null) finishZoneEdit(fast = true, save = false)
        if (editing) { editing = false; hidePanel(fast = true); hideEditBar(fast = true) }
        hideLoading(fast = true)
        hideNotice()
        removeRemain()
        removeStat()
        removeWheel()
        removeStatPop()
        main.removeCallbacks(resizeTick); rsActive = false; rsTickPosted = false
        liveD = -1; liveLen = -1
        fadingPreview = false
        strip?.animate()?.cancel()
        try { strip?.let { wm?.removeView(it) } } catch (_: Exception) {}
        try { chip?.let { wm?.removeView(it) } } catch (_: Exception) {}
        strip = null; chip = null
    }

    /** 게임이 있는 화면으로 오버레이를 옮긴다 (창을 떼었다가 그 화면에 다시 붙인다) */
    private fun moveToDisplay(display: Int) {
        if (display == shownDisplay) return
        if (!attachTo(display)) stopSelf()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun overlayType(): Int = when {
        useA11yWin -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else -> @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun screenSize(): Pair<Int, Int> {
        val w = wm ?: return resources.displayMetrics.widthPixels to resources.displayMetrics.heightPixels
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = w.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            resources.displayMetrics.widthPixels to resources.displayMetrics.heightPixels
        }
    }

    // ── 보스 사진 줄 ─────────────────────────────────────────────

    private val normalFlags =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private val editFlags =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    // ── 모드별 위치 (v4.9, 배포용 v2.1 이식) ───────────────────────────
    //
    // 태초와 침공은 보스 사진 자리가 조금 달라서, 보스 사진 줄과 80R 창의 위치·크기를 모드마다 따로 저장한다.
    //   • 평소: 지금 게임 모드(로비 인식으로 정해짐)의 위치로 보여 준다
    //   • [위치조절]: 지금 모드의 창만 조절 → [완료(저장)] 하면 그 모드만 저장
    //   • 앱을 처음 깔았을 때만: ① 태초(80R 확정 보스 + 태초 보스 8마리) → [완료] → ② 침공(80R 예상보스 + 침공 보스 11마리) 두 단계
    //     (이미 위치를 저장해 둔 사용자는 두 단계를 거치지 않고 지금 모드만 조절한다)

    /** 위치조절 중인 모드 (null = 조절 중 아님 → 게임 모드를 따른다) */
    private var editInv: Boolean? = null
    /** 처음 설치 때 두 단계 조절 — 0 = 평소, 1 = ① 태초, 2 = ② 침공 */
    private var setupStep = 0
    /** 지금 창에 반영해 둔 모드 */
    private var appliedLayoutInv: Boolean? = null

    private fun wantLayoutInv(): Boolean = editInv ?: (Bus.mode == tv.gapja.monitor.core.GameMode.INVASION)

    /** 보여 줄 모드가 바뀌었으면 그 모드에 저장된 자리로 보스 사진 줄과 80R 창을 옮긴다 */
    private fun syncLayoutMode() {
        val inv = wantLayoutInv()
        Prefs.layoutInv = inv
        if (appliedLayoutInv == inv) return
        appliedLayoutInv = inv
        // 보스 사진 줄 — 저장값은 평소(여백 2dp) 기준 '첫 줄' 자리
        val v = strip
        val lp = stripLp
        if (v != null && lp != null) {
            val e = if (editing) editPadDelta() else 0
            lp.x = Prefs.overlayX(this) - e
            lp.y = Prefs.overlayY(this) - e
            wrapShift = 0
            try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
            placeStripRightIfNew(v)
        }
        // 80R 창 — 이 모드의 자리·크기로 다시 만든다 (필요할 때 syncRemain 이 다시 띄운다)
        if (remain != null) removeRemain()
    }

    /**
     * 이 모드에서 한 번도 옮기지 않았으면 화면 오른쪽 끝에 붙인다.
     * v5.0: 가로 화면 속에 세로 게임 화면(양옆 검은 띠)이 있으면 그 게임 화면의 오른쪽 끝에 붙인다 (세로 기준).
     */
    private fun placeStripRightIfNew(v: BossStripView) {
        if (Prefs.hasOverlayPos(this)) return
        v.post {
            val lp = stripLp ?: return@post
            if (strip !== v || Prefs.hasOverlayPos(this) || v.width <= 0) return@post
            val (sw, _) = screenSize()
            val right = Bus.gameArea?.let { (it[1] * sw).toInt().coerceIn(1, sw) } ?: sw
            lp.x = max(0, right - v.width - dp(8))
            try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
        }
    }

    /** 마지막으로 보스 사진 줄 기본 자리에 반영한 세로 게임 화면 (v5.0) — 같으면 다시 맞추지 않는다 */
    private var stripAreaKey = 0

    /** 세로 게임 화면을 새로 찾았거나 사라졌으면, 위치를 옮긴 적 없는 보스 사진 줄을 기본 자리로 다시 붙인다 */
    private fun syncStripToGameArea() {
        val a = Bus.gameArea
        val key = if (a == null) 0 else (a[0] * 1000).toInt() * 1000 + (a[1] * 1000).toInt() + 1
        if (key == stripAreaKey) return
        stripAreaKey = key
        val v = strip ?: return
        if (!editing && !Prefs.hasOverlayPos(this)) placeStripRightIfNew(v)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildStrip() {
        val v = BossStripView(uiCtx)
        strip = v
        wrapShift = 0
        // 지금 보여 줄 모드의 자리로 만든다
        Prefs.layoutInv = wantLayoutInv()
        appliedLayoutInv = Prefs.layoutInv
        stripLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(), stripFlags(), PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = Prefs.overlayX(this@OverlayService)
            y = Prefs.overlayY(this@OverlayService)
            alpha = stripAlpha()
        }

        // 끌어서 이동 (언제든) / 조절 모드에서는 테두리의 주황 점 8개로 크기 조절
        var handle = 0                     // 0 이면 이동
        var sx = 0f; var sy = 0f
        var ox = 0; var oy = 0
        v.setOnTouchListener { _, ev ->
            val lp = stripLp ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = ev.rawX; sy = ev.rawY; ox = lp.x; oy = lp.y
                    handle = v.hitHandle(ev.x, ev.y)
                    if (handle != 0) beginResize(v, lp, handle)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - sx; val dy = ev.rawY - sy
                    if (handle == 0) {
                        lp.x = ox + dx.toInt(); lp.y = oy + dy.toInt()
                        try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
                    } else {
                        dragResize(dx, dy)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (handle != 0) endResize() else saveStripPos(lp)
                    handle = 0
                    true
                }
                else -> false
            }
        }

        try {
            wm?.addView(v, stripLp)
        } catch (e: Exception) {
            // 여기서 서비스를 끝내지 않는다 — 다른 방법(다른 창 종류·기본 화면)으로 다시 시도한다
            addFailed = true
            lastAddError = "${e.javaClass.simpleName}: ${e.message}"
        }
        // 처음 설치(한 번도 옮기지 않음)면 화면 오른쪽 끝에 붙여서 띄운다 (v4.5) — 옮기면 그 자리를 기억한다
        placeStripRightIfNew(v)
    }

    /**
     * 조절 중에는 테두리·점 자리(여백)가 평소보다 12dp 넓다 (14dp ↔ 2dp).
     * 그래서 조절 모드를 켜고 끌 때 창을 이만큼 옮겨서, 사진이 눈에 보이는 자리는 그대로 두고
     * 저장할 때는 평소(여백 2dp) 기준 자리로 바꿔서 저장한다. (v3.0 — 저장하면 왼쪽으로 밀리던 버그 수정)
     */
    private fun editPadDelta(): Int = dp(14) - dp(2)

    /** 줄바꿈 때문에 옮겨 둔 만큼과 조절 모드 여백 차이를 빼고, '첫 줄' 자리를 저장한다 */
    private fun saveStripPos(lp: WindowManager.LayoutParams) {
        val e = if (editing) editPadDelta() else 0
        if (Prefs.overlayVertical(this)) Prefs.setOverlayPos(this, lp.x + wrapShift + e, lp.y + e)
        else Prefs.setOverlayPos(this, lp.x + e, lp.y + wrapShift + e)
    }

    // ── 사진 줄 크기 조절 (점 8개) ─────────────────────────────────
    //
    // 어느 점을 끌든 '줄바꿈 없이' 전체 크기만 바뀐다. (한 줄에 놓인 사진 수는 그대로)
    //   • 변 가운데 점  → 그 변이 손가락을 따라가도록 크기 변경
    //   • 모서리 점     → 가로·세로 비율을 지키며 대각선 방향으로 키우고 줄임
    // 반대편 모서리는 제자리에 고정된다. 손가락보다 살짝 느리게(RESIZE_DAMPING) 따라가고,
    // 화면에는 매 프레임 조금씩 다가가며(RESIZE_EASE) 그려서 뚝뚝 끊기지 않게 한다.

    private var rsActive = false          // 조절 중이거나, 손을 뗀 뒤 목표 크기까지 따라가는 중
    private var rsDragging = false        // 손가락이 닿아 있는 중
    private var rsTickPosted = false
    private var rsHandle = 0
    private var rsOx = 0; private var rsOy = 0
    private var rsW0 = 0; private var rsH0 = 0
    private var rsD0 = 0
    private var rsPer = 1
    private var rsCur = 0f                // 지금 그리는 사진 지름(px)
    private var rsTgt = 0f                // 목표 지름(px)

    /** 조절 중 화면에 그리는 사진 지름·줄 길이(px). -1 이면 저장된 설정값을 쓴다 */
    private var liveD = -1
    private var liveLen = -1

    /** 렌더링 때 '줄바꿈으로 옮긴 만큼'을 창 위치에 다시 반영하지 않는다 (조절 중에는 위치를 직접 계산) */
    private var skipShiftAdjust = false

    private fun beginResize(v: BossStripView, lp: WindowManager.LayoutParams, h: Int) {
        if (rsActive) commitResize()      // 아직 따라가는 중이었으면 먼저 확정한다
        rsActive = true; rsDragging = true; rsHandle = h
        rsOx = lp.x; rsOy = lp.y
        rsW0 = v.width; rsH0 = v.height
        rsD0 = v.d
        rsPer = v.linesPerRow()
        rsCur = v.d.toFloat(); rsTgt = rsCur
    }

    private fun dragResize(dx: Float, dy: Float) {
        val v = strip ?: return
        val k = RESIZE_DAMPING
        val hd = rsHandle
        val pad2 = v.padPx() * 2
        val iw = max(1, rsW0 - pad2).toFloat()
        val ih = max(1, rsH0 - pad2).toFloat()
        var num = 0f; var den = 0f
        if ((hd and BossStripView.H_RIGHT) != 0 || (hd and BossStripView.H_LEFT) != 0) {
            val dW = (if ((hd and BossStripView.H_RIGHT) != 0) dx else -dx) * k
            num += dW * iw; den += iw * iw
        }
        if ((hd and BossStripView.H_BOTTOM) != 0 || (hd and BossStripView.H_TOP) != 0) {
            val dH = (if ((hd and BossStripView.H_BOTTOM) != 0) dy else -dy) * k
            num += dH * ih; den += ih * ih
        }
        // 한 변이면 그 변의 늘어난 비율, 모서리면 대각선 방향으로 사영한 비율
        val scale = if (den > 0f) 1f + num / den else 1f
        rsTgt = (rsD0 * scale).coerceIn(dp(20).toFloat(), max(dp(20), maxStripD(v)).toFloat())
        ensureResizeTick()
    }

    /** 화면 안에 다 들어가는 가장 큰 사진 지름(px) — 줄이 화면 밖으로 나가지 않게 */
    private fun maxStripD(v: BossStripView): Int {
        val (sw, sh) = screenSize()
        val vertical = Prefs.overlayVertical(this)
        val pad2 = v.padPx() * 2; val gap = v.gapPx()
        // 사진 줄은 늘 한 줄 — 사진 수만큼 길게 놓아도 화면 안에 들어가는 크기까지만
        val per = max(1, v.itemCount())
        val along = (if (vertical) sh else sw) - pad2 - (per - 1) * gap
        val across = (if (vertical) sw else sh) - pad2
        return min(dp(160), min(along / per, across))
    }

    private fun endResize() {
        rsDragging = false
        val dens = resources.displayMetrics.density
        // 설정에는 dp 정수로 저장되므로, 손을 떼면 가장 가까운 dp 로 맞춰서 끝낸다
        rsTgt = dp(Math.round(rsTgt / dens)).toFloat().coerceIn(dp(20).toFloat(), dp(160).toFloat())
        ensureResizeTick()
    }

    private fun ensureResizeTick() {
        if (rsTickPosted) return
        rsTickPosted = true
        main.post(resizeTick)
    }

    private val resizeTick = object : Runnable {
        override fun run() {
            rsTickPosted = false
            if (!rsActive) return
            var cur = rsCur + (rsTgt - rsCur) * RESIZE_EASE
            if (kotlin.math.abs(rsTgt - cur) < 0.6f) cur = rsTgt
            rsCur = cur
            applyStripSize(cur.roundToInt())
            if (cur != rsTgt) { rsTickPosted = true; main.postDelayed(this, 16) }
            else if (!rsDragging) commitResize()
        }
    }

    /** 사진 지름을 dd(px) 로 맞추고, 반대편 모서리가 제자리에 있도록 창 위치를 옮긴다 */
    private fun applyStripSize(dd: Int) {
        val v = strip ?: return
        val lp = stripLp ?: return
        val per = rsPer
        liveD = dd
        liveLen = per * dd + (per - 1) * v.gapPx()
        val (w, h) = v.sizeFor(dd, per)
        lp.x = if ((rsHandle and BossStripView.H_LEFT) != 0) rsOx + (rsW0 - w) else rsOx
        lp.y = if ((rsHandle and BossStripView.H_TOP) != 0) rsOy + (rsH0 - h) else rsOy
        skipShiftAdjust = true
        try { render() } finally { skipShiftAdjust = false }
    }

    /** 조절이 끝나면 크기·길이·위치를 저장한다 */
    private fun commitResize() {
        main.removeCallbacks(resizeTick); rsTickPosted = false
        val dens = resources.displayMetrics.density
        val dd = liveD; val len = liveLen
        rsActive = false; rsDragging = false
        if (dd > 0) {
            Prefs.setOverlayMaxDp(this, Math.round(dd / dens))
            // 길이는 올림 + 1dp 여유 — 반올림 오차로 한 장이 다음 줄로 밀려나지 않게
            Prefs.setOverlayLengthDp(this, kotlin.math.ceil(len / dens).toInt() + 1)
        }
        liveD = -1; liveLen = -1
        stripLp?.let { saveStripPos(it) }
        render()
    }

    // ── [보스설정] 버튼 (누르면 보스캡처 · 위치조절 · 보스리셋 · 음성만 · 홈앱이동 · 종료) ─────────────

    private var chipMain: TextView? = null
    /**
     * v5.8: [보스설정] 바로 아래 한 줄 — '보스이름, 2배' ('2배' 초록 · '1배' 흰색). 보스가 인식된 뒤에만 보인다.
     * [보스설정] 버튼이 흐려져도 이 글자는 또렷하게 둔다. 이름이 길면 줄이지 않고 옆으로 넓어진다.
     */
    private var chipTag: TextView? = null
    private var chipTagKey = ""
    /** [보스설정] 을 끄는 중인지 — 끄는 동안에는 폭이 바뀌어도 창을 따로 옮기지 않는다 */
    private var chipDragging = false
    /** 창 안에서 버튼 왼쪽 자리 — 아래 글자가 길어져 창이 넓어져도 버튼은 제자리에 있게 */
    private var chipBtnLeft = -1
    /** 처음(한 번도 옮기기 전) 눈에 띄게 깜박이는 효과 */
    private var chipPulse: android.animation.ObjectAnimator? = null
    private var chipMenu: LinearLayout? = null
    private val chipMenuBtns = ArrayList<TextView>()
    private var chipScaleApplied = -1

    /** 1분 동안 안 쓰면 버튼을 흐리게 해서 게임 중에 덜 거슬리게 한다 */
    private val fadeRunnable = Runnable {
        // 아직 한 번도 옮기지 않아 강조 중이면 흐리게 하지 않는다 (처음 쓰는 사람이 버튼을 찾을 수 있게)
        // v5.7: 버튼만 흐리게 — 아래 보스 이름 · 배속 글자는 또렷하게 둔다
        if (Prefs.chipMoved(this) && chipPulse == null) chipMain?.animate()?.alpha(IDLE_ALPHA)?.setDuration(600)?.start()
    }

    /**
     * [보스설정] 버튼 강조 (v4.4).
     * 처음 설치하면 버튼이 눈에 안 띌 수 있어서, 한 번이라도 옮기기 전까지는
     * 빨간 바탕 + 흰 굵은 글씨 + 흰 테두리로 천천히 깜박인다. 옮기면 평소 모양(검은 반투명)으로 돌아간다.
     */
    private fun applyChipHighlight(on: Boolean) {
        val b = chipMain ?: return
        val bg = b.background as? GradientDrawable ?: return
        chipPulse?.cancel(); chipPulse = null
        b.alpha = 1f
        if (on) {
            bg.setColor(Color.parseColor("#F2E53935"))
            bg.setStroke(dp(2), Color.WHITE)
            chipPulse = android.animation.ObjectAnimator.ofFloat(b, View.ALPHA, 1f, 0.45f).apply {
                duration = 700
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                start()
            }
        } else {
            bg.setColor(Color.parseColor("#B3000000"))
            bg.setStroke(dp(1), Color.parseColor("#801ABC9C"))
        }
        chipTone = null
    }

    /** 지금 버튼 바탕색 — null = 평소(검정), "태초" / "침공" = 모드 색 (v4.9) */
    private var chipTone: String? = null

    /**
     * [보스설정] 버튼 바탕색을 모드 색으로 (태초 = 파랑, 침공 = 주황 — 메뉴의 [태초]/[침공] 버튼과 같은 색) (v4.9).
     * tone 이 null 이면 평소 모양(검정 바탕)으로. 처음 강조(빨강 깜빡임) 중에는 건드리지 않는다.
     */
    private fun applyChipTone(tone: String?) {
        if (chipPulse != null) return
        if (chipTone == tone) return
        val bg = chipMain?.background as? GradientDrawable ?: return
        when (tone) {
            "침공" -> { bg.setColor(Color.parseColor("#E6E67E22")); bg.setStroke(dp(1), Color.parseColor("#CCFFFFFF")) }
            "태초" -> { bg.setColor(Color.parseColor("#E62E86C1")); bg.setStroke(dp(1), Color.parseColor("#CCFFFFFF")) }
            else -> { bg.setColor(Color.parseColor("#B3000000")); bg.setStroke(dp(1), Color.parseColor("#801ABC9C")) }
        }
        chipTone = tone
    }

    /** 평소 버튼 글자 ('보스설정' · 멈춤 · ⏸ · 캡처중.. · 저장됨) (v4.9) */
    private fun baseChipText(): String = when {
        capturing -> "캡처중.."
        chipFlash != null -> chipFlash!!
        !Bus.running -> "보스설정 · 멈춤"
        Bus.paused -> "보스설정 · ⏸"
        else -> "보스설정"
    }

    /**
     * [보스설정] 아래 한 줄 — '마지막으로 인식된 보스 이름, 지금 배속' (v5.8).
     * 보스 인식 중이고 메뉴가 닫혀 있을 때만 보인다. 배속: 자동이면 화면에서 읽은 배속('2배' 초록 · '1배' 흰색),
     * 고정이면 태초 '2배' · 침공 '배속고정'.
     */
    private fun syncModeTag() {
        val t = chipTag ?: return
        val show = Bus.running && Bus.activated.isNotEmpty() && chipMenu?.visibility != View.VISIBLE
        val inv = Bus.mode == tv.gapja.monitor.core.GameMode.INVASION
        val name = Bus.activated.lastOrNull() ?: ""
        val locked = Prefs.speedLock(this)
        val (stxt, scol) = when {
            !locked && Bus.speed >= 2 -> "2배" to SPEED_GREEN
            !locked -> "1배" to Color.WHITE
            inv -> "배속고정" to Color.parseColor("#FFD5DBDB")
            else -> "2배" to SPEED_GREEN
        }
        val key = "$name|$stxt|$scol"
        if (key != chipTagKey) {
            chipTagKey = key
            val full = "$name, $stxt"
            t.text = SpannableString(full).apply {
                setSpan(ForegroundColorSpan(scol), full.length - stxt.length, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val vis = if (show) View.VISIBLE else View.GONE
        if (t.visibility != vis) t.visibility = vis
        // 보스 인식 뒤 게임 중에는 버튼 글자를 지금 모드('태초모드' / '침공모드')로, 바탕도 모드 색으로 바꾼다.
        // 메뉴를 열었을 때 · 로비로 돌아왔을 때 · 평소에는 '보스설정' (캡처 중엔 '캡처중..', 캡처 직후엔 '저장됨')
        val b = chipMain ?: return
        if (show && !capturing && chipFlash == null) {
            val label = if (inv) "침공모드" else "태초모드"
            if (b.text != label) b.text = label
            applyChipTone(if (inv) "침공" else "태초")
        } else {
            if (b.text == "태초모드" || b.text == "침공모드") b.text = baseChipText()
            applyChipTone(null)
        }
    }

    private fun wakeChip() {
        chip?.animate()?.cancel()
        chip?.alpha = 1f
        if (chipPulse == null) { chipMain?.animate()?.cancel(); chipMain?.alpha = 1f }
        main.removeCallbacks(fadeRunnable)
        main.postDelayed(fadeRunnable, IDLE_FADE_MS)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildChip() {
        val box = LinearLayout(uiCtx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val mainBtn = TextView(uiCtx).apply {
            text = "보스설정"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#B3000000"))
                setStroke(dp(1), Color.parseColor("#801ABC9C"))
            }
        }
        chipMain = mainBtn
        // 버튼은 글자에 맞게 (아래 작은 글씨 폭에 눌려 '설정' 이 잘리지 않게), '보스설정' 정도의 최소 폭 (v4.5)
        mainBtn.minWidth = dp(76)
        box.addView(mainBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        // v5.8: 마지막으로 인식된 보스 이름 + 지금 배속을 한 줄로 ('콜디스트, 2배') — 버튼이 흐려져도 이 글자는 또렷하게.
        // 버튼과 같은 창이라 버튼을 옮기면 같이 움직인다. 이름이 길면 줄이지 않고 전체가 옆으로 넓어진다.
        val tag = TextView(uiCtx).apply {
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setShadowLayer(dp(2).toFloat(), 0f, 0f, Color.BLACK)
            setPadding(dp(6), dp(1), dp(6), dp(2))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#66000000"))
            }
            visibility = View.GONE
        }
        chipTag = tag; chipTagKey = ""
        box.addView(tag, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).also { it.topMargin = dp(2) })

        val menu = LinearLayout(uiCtx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(4), 0, 0)
        }
        fun menuBtn(text: String, color: String, action: () -> Unit) = TextView(uiCtx).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor(color))
            }
            setOnClickListener {
                wakeChip()
                setMenuShown(menu, false)   // v5.6: 메뉴는 부드럽게 흐려지며 닫힌다
                action()
            }
        }
        val startBtn = menuBtn("시작", "#E616A085") { startFromOverlay() }
        // v5.8: [일시정지] 는 메인 화면으로 옮겼다 — 메인 화면 체크로 이 메뉴에도 다시 넣을 수 있다
        val pauseBtn = menuBtn("일시정지", "#E67F8C8D") { togglePause() }
        val capBtn = menuBtn("보스캡처", "#E62980B9") { takeSnapshot() }
        val resetBtn = menuBtn("보스리셋", "#E6D35400") { resetBosses() }
        val voiceBtn = menuBtn("음성만", "#E6B7950B") { toggleVoiceOnly() }
        // [태초] ⇄ [침공] — 로비 인식이 안 됐을 때 모드를 손으로 바꾼다 (글자는 지금 모드)
        val modeBtn = menuBtn(Bus.mode.label, "#E62E86C1") { toggleModeByHand() }
        // [오인식] — 방금 인식된 보스가 잘못이면 지우고, 그 순간 화면을 깃허브로 보낸다
        val misfireBtn = menuBtn("오인식", "#E68E3B5C") { reportMisfire() }
        menuStart = startBtn; menuPause = pauseBtn; menuCapture = capBtn; menuReset = resetBtn
        menuVoice = voiceBtn; menuMode = modeBtn; menuMisfire = misfireBtn
        // [인식위치] — 보스를 찾는 네모(전체보스·시공보스)를 게임 화면에서 보고 옮기고 크기를 바꾼다 (v3.6)
        val zoneBtn = menuBtn("인식위치", "#E6119DA4") { toggleZoneEdit() }
        menuZone = zoneBtn
        // v5.8: [2배속고정] ⇄ [자동배속] — 지금 상태가 글자로 보이고, 누르면 바뀐다 (메인 화면 배속 버튼과 같은 기능)
        val speedBtn = menuBtn("2배속고정", "#E616A085") { toggleSpeedLock() }
        // v5.8: [캡처함] · [저장보스] — 메인 화면에서 체크하면 나온다 (처음에는 꺼져 있음)
        val snapsBtn = menuBtn("캡처함", "#E616A085") { openScreen(SnapsActivity::class.java) }
        val galleryBtn = menuBtn("저장보스", "#E62980B9") { openScreen(GalleryActivity::class.java) }
        menuSpeed = speedBtn; menuSnaps = snapsBtn; menuGallery = galleryBtn
        val items = listOf(
            startBtn, pauseBtn, capBtn,
            menuBtn("위치조절", "#E616A085") { if (editing) finishEditStep() else startEditing() },
            zoneBtn,
            resetBtn,
            misfireBtn,
            modeBtn,
            speedBtn,
            voiceBtn,
            snapsBtn,
            galleryBtn,
            menuBtn("홈앱이동", "#E68E44AD") { openHome() },
            menuBtn("종료", "#E6C0392B") { exitApp() }
        )
        chipMenuBtns.clear()
        for (b in items) {
            chipMenuBtns.add(b)
            menu.addView(b, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { it.topMargin = dp(3) })
        }
        chipMenu = menu
        box.addView(menu, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        chip = box
        applyChipScale()

        val (sw, _) = screenSize()
        chipLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // 처음에는 화면 왼쪽 위, 위에서 약 2cm 아래 (2cm ≈ 126dp). 옮기면 그 자리를 기억한다
            x = Prefs.chipX(this@OverlayService, dp(8))
            y = Prefs.chipY(this@OverlayService, dp(126))
        }

        // [보스설정] 버튼: 짧게 누르면 메뉴 열기/닫기, 끌면 위치 이동
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        mainBtn.setOnTouchListener { _, ev ->
            val lp = chipLp ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    wakeChip()
                    sx = ev.rawX; sy = ev.rawY; ox = lp.x; oy = lp.y; moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.abs(ev.rawX - sx) + kotlin.math.abs(ev.rawY - sy) > dp(10)) moved = true
                    if (moved) {
                        chipDragging = true
                        lp.x = ox + (ev.rawX - sx).toInt(); lp.y = oy + (ev.rawY - sy).toInt()
                        try { wm?.updateViewLayout(box, lp) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    chipDragging = false
                    if (moved) {
                        val first = !Prefs.chipMoved(this)
                        // v5.8: 버튼 왼쪽 자리로 저장한다 (아래 글자 폭과 상관없이 버튼이 늘 같은 자리에 나오게)
                        Prefs.setChipPos(this, lp.x + mainBtn.left, lp.y)
                        // 처음 한 번 옮기면 강조를 끄고 평소 모양으로
                        if (first) { Prefs.setChipMoved(this, true); applyChipHighlight(false) }
                    } else {
                        refreshMenu()
                        setMenuShown(menu, menu.visibility != View.VISIBLE || menuClosing)
                        syncModeTag()
                    }
                    wakeChip()
                    true
                }
                MotionEvent.ACTION_CANCEL -> { chipDragging = false; true }
                else -> false
            }
        }
        // v5.8: 아래 한 줄 글자(보스이름, 배속)나 메뉴 때문에 창 폭이 바뀌면, 버튼이 제자리에 있도록 창을 옆으로 맞춘다
        // 처음 붙일 때 창 왼쪽 = 버튼 왼쪽(저장된 자리)이므로 0 에서 시작한다
        chipBtnLeft = 0
        box.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val nl = mainBtn.left
            val old = chipBtnLeft
            chipBtnLeft = nl
            if (old < 0 || nl == old || chipDragging) return@addOnLayoutChangeListener
            val d = old - nl
            box.post {
                val lp = chipLp ?: return@post
                if (chip !== box) return@post
                lp.x += d
                try { wm?.updateViewLayout(box, lp) } catch (_: Exception) {}
            }
        }
        try { wm?.addView(box, chipLp) } catch (e: Exception) {
            addFailed = true
            lastAddError = "${e.javaClass.simpleName}: ${e.message}"
        }
        if (!Prefs.chipMoved(this)) applyChipHighlight(true)
        syncModeTag()
        wakeChip()
    }

    /** 메뉴가 흐려지며 닫히는 중인지 (v5.6) */
    private var menuClosing = false

    /** [보스설정] 메뉴 열기/닫기 — 열 때는 살짝 나타나고, 닫을 때는 부드럽게 흐려진 뒤 접힌다 (v5.6) */
    private fun setMenuShown(menu: View, show: Boolean) {
        menu.animate().cancel()
        if (show) {
            menuClosing = false
            if (menu.visibility != View.VISIBLE) menu.alpha = 0f
            menu.visibility = View.VISIBLE
            menu.animate().alpha(1f).setDuration(POPUP_FADE_IN_MS).start()
        } else {
            if (menu.visibility != View.VISIBLE) return
            menuClosing = true
            menu.animate().alpha(0f).setDuration(POPUP_FADE_MS).withEndAction {
                if (menuClosing) {
                    menuClosing = false
                    menu.visibility = View.GONE
                    menu.alpha = 1f
                    syncModeTag()
                }
            }.start()
        }
    }

    /** 오버레이 창을 터치를 막고 부드럽게 흐리게 한 뒤 뗀다 — 모든 팝업·설정창은 이렇게 사라진다 (v5.6) */
    private fun fadeRemove(v: View, lp: WindowManager.LayoutParams?) {
        lp?.let {
            it.flags = it.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            try { wm?.updateViewLayout(v, it) } catch (_: Exception) {}
        }
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(POPUP_FADE_MS).withEndAction {
            try { wm?.removeView(v) } catch (_: Exception) {}
        }.start()
    }

    private var menuStart: TextView? = null
    private var menuPause: TextView? = null
    private var menuCapture: TextView? = null
    private var menuReset: TextView? = null
    private var menuVoice: TextView? = null
    private var menuMode: TextView? = null
    private var menuMisfire: TextView? = null
    private var menuSpeed: TextView? = null
    private var menuSnaps: TextView? = null
    private var menuGallery: TextView? = null

    /**
     * 감시 상태와 메인 화면의 '[보스설정] 메뉴 버튼' 체크에 맞게 메뉴를 바꾼다 (v5.8).
     *   항상     → 위치조절 · 홈앱이동 · 종료 (멈춤이면 맨 위에 시작)
     *   체크한 것 → 보스캡처 · 인식위치 · 보스리셋 · 오인식 · 태초/침공 · 배속 · 음성만 · (일시정지 · 캡처함 · 저장보스)
     *   일시정지 중이면 [재개] 는 체크와 상관없이 보인다. [음성만] 을 눌러 둔 동안에도 [사진표시] 는 보인다.
     */
    private fun refreshMenu() {
        val run = Bus.running
        fun on(k: String) = Prefs.menuBtnOn(this, k)
        fun vis(b: View?, show: Boolean) {
            val v = if (show) View.VISIBLE else View.GONE
            if (b != null && b.visibility != v) b.visibility = v
        }
        vis(menuStart, !run)
        vis(menuPause, run && (on("pause") || Bus.paused))
        vis(menuCapture, run && on("capture"))
        vis(menuZone, on("zone") || zoneView != null)
        vis(menuReset, run && on("reset"))
        vis(menuMode, run && on("mode"))
        vis(menuMisfire, run && Bus.activated.isNotEmpty() && on("misfire"))
        vis(menuSpeed, on("speed"))
        vis(menuVoice, on("voice") || Prefs.voiceOnly(this))
        vis(menuSnaps, on("snaps"))
        vis(menuGallery, on("gallery"))
        // [2배속고정] / [자동배속] — 지금 상태 (메인 화면 배속 버튼과 같은 색)
        menuSpeed?.let { b ->
            val locked = Prefs.speedLock(this)
            val t = if (locked) "2배속고정" else "자동배속"
            if (b.text != t) {
                b.text = t
                (b.background as? GradientDrawable)?.setColor(
                    Color.parseColor(if (locked) "#E616A085" else "#E69B59B6"))
            }
        }
        // [태초] / [침공] — 지금 모드 이름이 보이고, 누르면 반대 모드로 바뀐다
        menuMode?.let { b ->
            val inv = Bus.mode == tv.gapja.monitor.core.GameMode.INVASION
            val t = Bus.mode.label
            if (b.text != t) {
                b.text = t
                (b.background as? GradientDrawable)?.setColor(
                    Color.parseColor(if (inv) "#E6E67E22" else "#E62E86C1"))
            }
        }
        menuZone?.text = if (zoneView != null && !zoneFading) "인식위치 완료" else "인식위치"
        menuPause?.text = if (Bus.paused) "재개" else "일시정지"
        // [음성만] 을 누른 뒤에는 [사진표시] 로 바뀐다 (다시 누르면 사진이 보인다)
        val vo = Prefs.voiceOnly(this)
        menuVoice?.let { b ->
            val t = if (vo) "사진표시" else "음성만"
            if (b.text != t) {
                b.text = t
                (b.background as? GradientDrawable)?.setColor(
                    Color.parseColor(if (vo) "#E627AE60" else "#E6B7950B"))
            }
        }
        chipMain?.text = baseChipText()
        syncModeTag()
    }

    /** 보스캡처 저장 중 ([보스설정] 글자를 '캡처중..' 으로 둔다) */
    private var capturing = false

    /** 잠깐 보여 줄 버튼 글자 (캡처 뒤 '저장됨') — null 이면 평소 (v4.9) */
    private var chipFlash: String? = null
    private val clearFlash = Runnable { chipFlash = null; refreshMenu() }

    /** 버튼 글자를 잠깐(1.5초) 바꿨다가 원래대로 돌린다 (v4.9) */
    private fun flashChip(text: String) {
        main.removeCallbacks(clearFlash)
        chipFlash = text
        refreshMenu()
        wakeChip()
        main.postDelayed(clearFlash, 1500)
    }

    /** [시작] 게임 화면에서 바로 감시를 시작한다 (화면 공유 동의 창만 한 번 뜬다) */
    private fun startFromOverlay() {
        if (Prefs.useA11y(this) && BossA11yService.instance != null) {
            // 접근성 방식 — 확인창 없이 바로 시작
            CaptureService.startA11y(this, tv.gapja.monitor.core.GameMode.from(Prefs.mode(this)),
                Prefs.downscale(this), Prefs.intervalMs(this))
            Toast.makeText(this, "감시를 시작했습니다", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(Intent(this, ConsentActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (e: Exception) {
            Bus.log("⚠️ 시작 화면을 열지 못했습니다: ${e.message}")
        }
    }

    /** [일시정지]/[재개] 화면 공유는 그대로 두고 인식만 멈췄다 켠다 */
    private fun togglePause() {
        val pausing = !Bus.paused
        CaptureService.send(this, if (pausing) CaptureService.ACTION_PAUSE else CaptureService.ACTION_RESUME)
        Bus.paused = pausing
        refreshMenu()
        Bus.settingsChanged()   // 메인 화면의 [일시정지]/[재개] 글자도 맞춘다
        Toast.makeText(this, if (pausing) "인식을 잠시 멈췄습니다" else "인식을 다시 시작합니다", Toast.LENGTH_SHORT).show()
    }

    /** [2배속고정] ⇄ [자동배속] (v5.8) — 메인 화면 배속 버튼과 같은 기능 */
    private fun toggleSpeedLock() {
        val locked = !Prefs.speedLock(this)
        Prefs.setSpeedLock(this, locked)
        Bus.log(if (locked)
            "🔒 [배속 고정] 태초는 2배속, 침공은 앞 ${PcDefaults.INVASION_EARLY_2X_PCT}% 만 2배속으로 계산합니다."
            else "🔓 [배속 자동 인식] 게임의 ▶x2 버튼 색(초록 = 2배속, 회색 = 1배속)을 읽어서 계산합니다.")
        Toast.makeText(this,
            if (locked) "2배속고정 — 배속을 정해진 대로 계산합니다" else "자동배속 — 게임의 배속 버튼을 읽어서 계산합니다",
            Toast.LENGTH_SHORT).show()
        Bus.settingsChanged()
    }

    /** [캡처함] · [저장보스] — 앱 화면을 연다 (게임이 다른 화면(뮤뮤 탭)에 있으면 그 화면에) (v5.8) */
    private fun openScreen(cls: Class<*>) {
        if (editing) setEditing(false)
        try {
            val it = Intent(this, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val opened = if (shownDisplay > 0) try {
                startActivity(it, android.app.ActivityOptions.makeBasic()
                    .setLaunchDisplayId(shownDisplay).toBundle()); true
            } catch (_: Exception) { false } else false
            if (!opened) startActivity(it)
        } catch (e: Exception) {
            Bus.log("⚠️ 화면을 열지 못했습니다: ${e.message}")
            Toast.makeText(this, "화면을 열지 못했습니다", Toast.LENGTH_SHORT).show()
        }
    }

    /** 버튼 크기를 설정값에 맞춘다 (보스설정 → 위치조절 → 버튼 크기) */
    private fun applyChipScale() {
        val pct = Prefs.buttonScale(this)
        if (pct == chipScaleApplied) return
        chipScaleApplied = pct
        val k = pct / 100f
        chipMain?.apply {
            textSize = 13f * k
            setPadding((dp(12) * k).toInt(), (dp(7) * k).toInt(), (dp(12) * k).toInt(), (dp(7) * k).toInt())
            minWidth = (dp(76) * k).toInt()
        }
        chipTag?.textSize = 10.5f * k
        for (b in chipMenuBtns) {
            b.textSize = 13f * k
            b.setPadding((dp(10) * k).toInt(), (dp(8) * k).toInt(), (dp(10) * k).toInt(), (dp(8) * k).toInt())
        }
        chip?.let { v -> chipLp?.let { lp -> try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {} } }
    }

    /**
     * [음성만] / [사진표시] — 보스 사진과 예상보스 4마리 사진을 숨기거나 다시 보인다.
     * 인식·음성 안내는 그대로 계속된다. (위치조절 중에는 크기를 맞출 수 있게 예시 사진이 보인다)
     */
    private fun toggleVoiceOnly() {
        val on = !Prefs.voiceOnly(this)
        Prefs.setVoiceOnly(this, on)
        Toast.makeText(this,
            if (on) "음성만 — 보스 사진을 숨기고 음성으로만 알려 줍니다" else "사진표시 — 보스 사진을 다시 보여 줍니다",
            Toast.LENGTH_SHORT).show()
        render()
    }

    /** [보스리셋] 지금 판의 보스 사진을 모두 지운다 (침공 판은 순서가 기록된다) */
    /** [태초/침공] 로비를 못 알아봤을 때 모드를 손으로 바꾼다 — 자동 인식과 똑같이 처리된다 */
    private fun toggleModeByHand() {
        if (!Bus.running) {
            Toast.makeText(this, "감시 중이 아닙니다", Toast.LENGTH_SHORT).show(); return
        }
        CaptureService.send(this, CaptureService.ACTION_TOGGLE_MODE)
    }

    /** [오인식] 방금 인식된 보스를 지우고 그 순간 화면을 깃허브(png 저장소 misfire 폴더)로 보낸다 */
    private fun reportMisfire() {
        if (!Bus.running) {
            Toast.makeText(this, "감시 중이 아닙니다", Toast.LENGTH_SHORT).show(); return
        }
        CaptureService.send(this, CaptureService.ACTION_MISFIRE)
    }

    private fun resetBosses() {
        if (!Bus.running) {
            Toast.makeText(this, "감시 중이 아닙니다", Toast.LENGTH_SHORT).show(); return
        }
        CaptureService.send(this, CaptureService.ACTION_RESET)
        Toast.makeText(this, "보스 사진을 초기화했습니다", Toast.LENGTH_SHORT).show()
    }

    /**
     * [홈앱이동] 메인 화면(앱)으로 간다. 감시·게임 위 표시는 그대로 계속된다.
     * 게임이 다른 화면(뮤뮤 탭)에 있으면 메인 화면도 그 화면에 연다 (자르기 화면과 같은 방식).
     */
    private fun openHome() {
        if (editing) setEditing(false)
        try {
            val it = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            val opened = if (shownDisplay > 0) try {
                startActivity(it, android.app.ActivityOptions.makeBasic()
                    .setLaunchDisplayId(shownDisplay).toBundle()); true
            } catch (_: Exception) { false } else false
            if (!opened) startActivity(it)
        } catch (e: Exception) {
            Bus.log("⚠️ 메인 화면을 열지 못했습니다: ${e.message}")
            Toast.makeText(this, "메인 화면을 열지 못했습니다", Toast.LENGTH_SHORT).show()
        }
    }

    /** [종료] 감시와 게임 위 표시를 멈추고 앱을 닫는다 */
    private fun exitApp() {
        if (editing) setEditing(false)
        Toast.makeText(this, "운빨보스알림을 종료합니다", Toast.LENGTH_SHORT).show()
        if (Bus.running) {
            CaptureService.send(this, CaptureService.ACTION_EXIT)
        } else {
            Bus.exitApp()
            stopSelf()
        }
    }

    // ── 조절 모드 ────────────────────────────────────────────────

    /** 사진 줄 창의 터치 설정 — 조절 중이거나 '터치 통과' 를 껐으면 터치를 받는다 */
    private fun stripFlags(): Int =
        if (editing || !Prefs.stripPassThrough(this)) editFlags else normalFlags

    private fun stripAlpha(): Float =
        if (editing || !Prefs.stripPassThrough(this)) 1f else 0.8f

    /** 설정이 바뀌었으면 사진 줄 창에 반영한다 */
    private fun applyStripTouchMode() {
        val lp = stripLp ?: return
        val f = stripFlags(); val a = stripAlpha()
        if (lp.flags == f && lp.alpha == a) return
        lp.flags = f; lp.alpha = a
        try { wm?.updateViewLayout(strip, lp) } catch (_: Exception) {}
    }

    /** 위치조절을 끝낼 때 예시 사진이 천천히 흐려지며 사라지는 중인지 (v3.0) */
    private var fadingPreview = false

    /**
     * [위치조절] 시작 — 앱을 처음 깔았으면 ① 태초부터 두 단계, 아니면 지금 게임 모드만 조절한다 (v4.9)
     */
    private fun startEditing() {
        if (!Prefs.layoutSetupDone(this)) {
            setupStep = 1
            editInv = false
        } else {
            setupStep = 0
            editInv = Bus.mode == tv.gapja.monitor.core.GameMode.INVASION
        }
        setEditing(true)
    }

    /** [완료 (저장)] — 처음 설치 ① 태초를 마치면 ② 침공으로 넘어가고, 그 밖에는 조절을 끝낸다 (v4.9) */
    private fun finishEditStep() {
        if (setupStep == 1) {
            // ① 태초 저장 끝 → ② 침공 조절 화면으로 (위치·크기는 손을 뗄 때마다 이미 저장돼 있다)
            setupStep = 2
            editInv = true
            val reopen = panel != null   // 세부설정을 열어 두었으면 침공 내용으로 다시 연다
            hidePanel(fast = true)
            remainShownItems = emptyList()
            render()          // 침공 자리로 사진 줄·80R 창을 옮긴다
            if (reopen) showPanel()
            syncEditBar()
            Toast.makeText(this, "태초 위치를 저장했습니다. 이어서 침공 위치를 맞춰 주세요", Toast.LENGTH_SHORT).show()
            return
        }
        val savedName = if (editInv == true) "침공" else "태초"
        if (setupStep == 2) Prefs.setLayoutSetupDone(this, true)
        setEditing(false)     // 게임 모드의 자리로 돌아간다
        Toast.makeText(this, "${savedName} 위치를 저장했습니다", Toast.LENGTH_SHORT).show()
    }

    private fun setEditing(on: Boolean) {
        if (editing == on) return
        // 여백이 바뀌어도 사진이 눈에 보이는 자리는 그대로 두도록 창을 옮긴다 (저장 위치 어긋남 방지)
        stripLp?.let { lp ->
            val d = editPadDelta()
            if (on) { lp.x -= d; lp.y -= d } else { lp.x += d; lp.y += d }
        }
        // 인식된 보스가 없을 때만(= 예시 사진만 보일 때) 완료하면 2초 동안 흐려지며 사라진다.
        // 이미 인식된 보스가 있으면 예시는 바로 걷고 인식된 보스를 곧바로 보여 준다.
        val previewOnly = Bus.activated.isEmpty()
        editing = on
        // 조절을 끝내면(어떤 길로 끝내든) 게임 모드의 자리로 돌아간다 (v4.9)
        if (!on) { editInv = null; setupStep = 0 }
        cancelPreviewFade()
        applyStripTouchMode()
        // v5.6: 위치조절을 시작하면 화면 아래에 [✔ 완료 (저장)] [세부설정] 만 나온다.
        //       세부설정 창은 [세부설정] 을 눌러야 열리고, 그 안의 [닫기] 로 세부설정만 닫는다.
        if (on) showEditBar() else { hidePanel(); hideEditBar() }
        if (!on && previewOnly && strip != null && !Prefs.circleStyle(this)) startPreviewFade()
        render()
    }

    private fun startPreviewFade() {
        val v = strip ?: return
        fadingPreview = true
        v.animate().cancel()
        v.alpha = Prefs.bossOpacity(this) / 100f
        v.animate().alpha(0f).setDuration(PREVIEW_FADE_MS).withEndAction {
            if (fadingPreview) { fadingPreview = false; render() }
        }.start()
    }

    private fun cancelPreviewFade() {
        if (!fadingPreview) return
        fadingPreview = false
        strip?.animate()?.cancel()
    }

    private fun showPanel() {
        if (panel != null) return
        val box = LinearLayout(uiCtx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }
        // 화면이 작으면 위아래로 밀어서 볼 수 있게 (칸이 많아져도 '완료' 버튼이 화면 밖으로 나가지 않는다)
        val scroll = ScrollView(uiCtx).apply {
            isVerticalScrollBarEnabled = false
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#F0101A24"))
                setStroke(dp(1), Color.parseColor("#661ABC9C"))
            }
            addView(box)
        }
        fun label(t: String) = TextView(uiCtx).apply {
            text = t; setTextColor(Color.WHITE); textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
        }
        // 지금 조절하는 모드 (v4.9) — 태초 = 파랑, 침공 = 주황
        val inv = editInv == true
        box.addView(TextView(uiCtx).apply {
            text = (if (setupStep > 0) "처음 설정 ${setupStep}/2 · " else "") +
                    (if (inv) "침공모드 위치조절" else "태초모드 위치조절")
            setTextColor(Color.WHITE); textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(5), dp(6), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor(if (inv) "#E6E67E22" else "#E62E86C1"))
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .also { it.bottomMargin = dp(3) })

        // v5.8: 보스 사진 스타일 — 회전(가운데 큰 원) / v6.0 겹침 / 기존(사진 줄). 스타일마다 아래 설정 칸이 달라서 바꾸면 창을 다시 그린다
        val wheelOn = Prefs.circleStyle(this)
        fun pickBtn(t: String, sel: Boolean, onClick: () -> Unit) = Button(uiCtx).apply {
            text = t; setTextColor(Color.WHITE); isAllCaps = false; textSize = 12f
            minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0; setPadding(0, 0, 0, 0)
            setBackgroundColor(Color.parseColor(if (sel) "#1ABC9C" else "#3C4B5A"))
            setOnClickListener { onClick() }
        }
        val styleRow = LinearLayout(uiCtx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        styleRow.addView(label("스타일  "))
        for ((t, st) in listOf("회전" to Prefs.STYLE_WHEEL, "겹침" to Prefs.STYLE_STACK, "기존 (줄)" to Prefs.STYLE_STRIP)) {
            styleRow.addView(pickBtn(t, Prefs.bossStyle(this) == st) {
                if (Prefs.bossStyle(this) != st) {
                    Prefs.setBossStyle(this, st)
                    render()
                    main.post { if (panel != null) { hidePanel(fast = true); showPanel() } }
                }
            }, LinearLayout.LayoutParams(0, dp(32), 1f).also { it.setMargins(dp(3), 0, dp(3), 0) })
        }
        box.addView(styleRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .also { it.bottomMargin = dp(3) })

        // 보스흐림설정 — 보스 사진(남은 보스 4마리 포함)이 보이는 정도. 100% = 또렷하게
        val dimLabel = label("")
        fun syncDim() {
            val p = Prefs.bossOpacity(this)
            dimLabel.text = "보스흐림설정: $p%" + if (p >= 100) " (또렷하게)" else ""
        }
        syncDim()
        box.addView(dimLabel)
        box.addView(SeekBar(uiCtx).apply {
            setPadding(dp(10), dp(3), dp(10), dp(3))
            setMax(100 - 10)
            setProgress(Prefs.bossOpacity(this@OverlayService) - 10)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    if (!u) return
                    Prefs.setBossOpacity(this@OverlayService, p + 10); syncDim(); applyBossOpacity()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        // 보스볼륨 — 보스 알림 음성 크기 (0~100%, v3.8). 막대에서 손을 떼면 샘플 음성이 나온다
        val volLabel = label("")
        fun syncVol() {
            val p = Prefs.bossVolume(this)
            volLabel.text = "보스볼륨: $p%" + if (p >= 100) " (기본)" else if (p == 0) " (무음)" else ""
        }
        syncVol()
        try { if (sampleSpeaker == null) sampleSpeaker = Speaker(this) } catch (_: Exception) {}   // 샘플 음성 준비
        box.addView(volLabel)
        box.addView(SeekBar(uiCtx).apply {
            setPadding(dp(10), dp(3), dp(10), dp(3))
            setMax(100)
            setProgress(Prefs.bossVolume(this@OverlayService))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    if (!u) return
                    Prefs.setBossVolume(this@OverlayService, p); syncVol()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { sampleVoice() }
            })
        })

        if (wheelOn) {
            // v5.8 회전 · v6.0 겹침 스타일: 위·아래 칸 수 (4~6) · 겹침 정도
            val slotRow = LinearLayout(uiCtx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            slotRow.addView(label("위·아래 칸  "))
            val slotBtns = ArrayList<Pair<Int, Button>>()
            fun syncSlots() {
                val n = Prefs.wheelSlots(this)
                for ((k, b) in slotBtns) b.setBackgroundColor(Color.parseColor(if (k == n) "#1ABC9C" else "#3C4B5A"))
            }
            for (n in 4..6) {
                val b = pickBtn("${n}칸", false) { Prefs.setWheelSlots(this, n); syncSlots(); render() }
                slotBtns.add(n to b)
                slotRow.addView(b, LinearLayout.LayoutParams(0, dp(32), 1f).also { it.setMargins(dp(3), 0, dp(3), 0) })
            }
            syncSlots()
            box.addView(slotRow)
            // v6.0 겹침 정도 — 상자 크기와 상관없이 원끼리 겹치는 정도만 (0% = 딱 붙음 · 60% = 많이 겹침, 스타일마다 따로)
            val st = stackOn()
            val ovLabel = label("")
            fun syncOv() { ovLabel.text = "겹침 정도: ${Prefs.wheelOverlap(this, st)}%" }
            syncOv()
            box.addView(ovLabel)
            box.addView(SeekBar(uiCtx).apply {
                setPadding(dp(10), dp(3), dp(10), dp(3))
                setMax(WheelGeom.OVERLAP_MAX)
                setProgress(Prefs.wheelOverlap(this@OverlayService, st))
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                        if (!u) return
                        Prefs.setWheelOverlap(this@OverlayService, st, p); syncOv(); render()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })
            box.addView(label("상자를 끌면 이동 · 모서리 점 4개로 크기 (가로로 넓히면 가로 한 줄)").apply {
                textSize = 10f; setTypeface(typeface, Typeface.NORMAL); setTextColor(Color.parseColor("#FF8C9BA6"))
            })
        } else {
            // 배치
            val row = LinearLayout(uiCtx).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(label("배치  "))
            val hBtn = Button(uiCtx); val vBtn = Button(uiCtx)
            fun syncLayoutBtns() {
                val vert = Prefs.overlayVertical(this)
                vBtn.setBackgroundColor(Color.parseColor(if (vert) "#1ABC9C" else "#3C4B5A"))
                hBtn.setBackgroundColor(Color.parseColor(if (!vert) "#1ABC9C" else "#3C4B5A"))
            }
            for ((b, t, vert) in listOf(Triple(hBtn, "가로", false), Triple(vBtn, "세로", true))) {
                b.text = t; b.setTextColor(Color.WHITE); b.isAllCaps = false; b.textSize = 12f
                b.minHeight = 0; b.minimumHeight = 0; b.setPadding(0, 0, 0, 0)
                b.setOnClickListener {
                    Prefs.setOverlayVertical(this, vert)
                    Prefs.setOverlayLengthDp(this, 0)   // 방향이 바뀌면 길이는 화면 끝까지로 되돌린다
                    syncLayoutBtns(); render()
                }
                row.addView(b, LinearLayout.LayoutParams(0, dp(32), 1f).also { it.setMargins(dp(3), 0, dp(3), 0) })
            }
            syncLayoutBtns()
            box.addView(row)

            // 최대 크기 — 점으로 조절할 때와 똑같이, 줄바꿈 없이 크기만 바꾼다
            val sizeLabel = label("")
            fun syncSize() { sizeLabel.text = "사진 최대 크기: ${Prefs.overlayMaxDp(this)}dp" }
            syncSize()
            box.addView(sizeLabel)
            box.addView(SeekBar(uiCtx).apply {
                setPadding(dp(10), dp(3), dp(10), dp(3))
                setMax(160 - 20)
                setProgress(Prefs.overlayMaxDp(this@OverlayService) - 20)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                        if (!u) return
                        // 한 줄이 화면 밖으로 나가지 않는 크기까지만 키운다
                        val fit = strip?.let { sv -> max(dp(20), maxStripD(sv)) } ?: dp(160)
                        val dens = resources.displayMetrics.density
                        val wantDp = p + 20
                        val useDp = if (dp(wantDp) > fit) max(20, (fit / dens).toInt()) else wantDp
                        if (useDp != wantDp) s?.progress = useDp - 20
                        val dd = dp(useDp)
                        // 한 줄에 놓인 사진 수가 그대로이도록 줄 길이도 같이 맞춘다
                        strip?.let { sv ->
                            val per = sv.linesPerRow()
                            val len = per * dd + (per - 1) * sv.gapPx()
                            Prefs.setOverlayLengthDp(this@OverlayService,
                                kotlin.math.ceil(len / dens).toInt() + 1)
                        }
                        Prefs.setOverlayMaxDp(this@OverlayService, useDp); syncSize(); render()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })
        }

        fun check(t: String, get: () -> Boolean, set: (Boolean) -> Unit) = CheckBox(uiCtx).apply {
            text = t; setTextColor(Color.WHITE); textSize = 12f
            minHeight = 0; minimumHeight = 0; setPadding(dp(2), 0, 0, 0)
            isChecked = get()
            setOnCheckedChangeListener { _, v -> set(v); render() }
        }
        box.addView(check("보스 사진 전체 표시", { Prefs.overlayShowAll(this) }) { Prefs.setOverlayShowAll(this, it) })
        if (!wheelOn) {
            // 기존 스타일(사진 줄) 전용 — 회전 스타일은 지금 시공보스를 늘 보여 주고, 터치는 늘 통과한다
            box.addView(check("침공 특수보스 사진 표시", { Prefs.showSpecial(this) }) { Prefs.setShowSpecial(this, it) })
            box.addView(check("자동 축소 (보스가 늘면 줄여서 다 보이게)", { Prefs.autoShrink(this) }) { Prefs.setAutoShrink(this, it) })
            box.addView(check("사진 터치 통과 (사진 위도 게임이 눌림 · 대신 이동은 여기서만)", { Prefs.stripPassThrough(this) }) {
                Prefs.setStripPassThrough(this, it)
            })
        }
        box.addView(check("남은 보스 4마리 예측 (70R 보스 후 화면·음성)", { Prefs.remainEnabled(this) }) {
            Prefs.setRemainEnabled(this, it)
        })
        box.addView(check("태초 80R 확정 안내 (60R 보스 5초 후 화면·음성)", { Prefs.normal80Enabled(this) }) {
            Prefs.setNormal80Enabled(this, it)
        })
        // v5.3: 능력치 창 보이기 · 능력치별 음성 사용
        box.addView(check("능력치 화면 보이기 (방깍·공증·공속·마법회복)", { Prefs.statShow(this) }) {
            Prefs.setStatShow(this, it)
        })
        val statVoiceRow = LinearLayout(uiCtx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        statVoiceRow.addView(label("음성 ").apply { textSize = 11f })
        for (st in StatTiers.ALL) {
            statVoiceRow.addView(CheckBox(uiCtx).apply {
                text = st.label; setTextColor(Color.WHITE); textSize = 11f
                minHeight = 0; minimumHeight = 0; setPadding(0, 0, 0, 0)
                isChecked = Prefs.statVoiceOn(this@OverlayService, st)
                setOnCheckedChangeListener { _, v -> Prefs.setStatVoiceOn(this@OverlayService, st, v) }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        box.addView(statVoiceRow)
        box.addView(label("구간 체크 · 목소리 바꾸기 · 공증 터짐 기준은 앱의 [📊 능력치 알림 설정] 에서 합니다.").apply {
            textSize = 10f; setTypeface(typeface, Typeface.NORMAL); setTextColor(Color.parseColor("#FF8C9BA6"))
        })

        // [보스설정] 버튼 크기
        val btnLabel = label("")
        fun syncBtn() { btnLabel.text = "보스설정 버튼 크기: ${Prefs.buttonScale(this)}%" }
        syncBtn()
        box.addView(btnLabel)
        box.addView(SeekBar(uiCtx).apply {
            setPadding(dp(10), dp(3), dp(10), dp(3))
            setMax(200 - 60)
            setProgress(Prefs.buttonScale(this@OverlayService) - 60)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    if (!u) return
                    Prefs.setButtonScale(this@OverlayService, p + 60); syncBtn(); applyChipScale()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        // v5.6: 세부설정 창에는 [닫기] — 세부설정만 닫는다. 저장은 화면 아래 [✔ 완료 (저장)] 로.
        val close = TextView(uiCtx).apply {
            text = "닫기"
            setTextColor(Color.WHITE); textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#FF5D6D7E"))
            }
            setOnClickListener { hidePanel() }
        }
        box.addView(close, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)).also { it.topMargin = dp(4) })

        // ── v5.4: 설정 창을 끌어서 옮기고 크기를 바꾼다 ──
        //   • 위쪽 '⠿ 설정창' 줄을 끌면 이동 · [－][＋] 로 바로 작게/크게 · 오른쪽 아래 ◢ 를 끌면 자유롭게 크기 조절
        //   • 위치·크기는 기억한다 (처음에는 지금까지처럼 왼쪽 위/아래)
        scroll.background = null
        val frame = LinearLayout(uiCtx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#F0101A24"))
                setStroke(dp(1), Color.parseColor("#661ABC9C"))
            }
        }
        val header = LinearLayout(uiCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(6), dp(2))
        }
        val grabText = TextView(uiCtx).apply {
            text = "⠿ 설정창 (여기를 끌어서 이동)"
            setTextColor(Color.parseColor("#FF8C9BA6")); textSize = 11f
        }
        header.addView(grabText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        fun sizeBtn(t: String, f: Float) = TextView(uiCtx).apply {
            text = t; setTextColor(Color.WHITE); textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor("#FF2C3E50")) }
            setOnClickListener { resizePanelBy(f) }
        }
        header.addView(sizeBtn("－", 0.85f), LinearLayout.LayoutParams(dp(34), dp(28)).also { it.marginEnd = dp(4) })
        header.addView(sizeBtn("＋", 1.18f), LinearLayout.LayoutParams(dp(34), dp(28)))
        frame.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        frame.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val grip = TextView(uiCtx).apply {
            text = "◢"; setTextColor(Color.parseColor("#FF1ABC9C")); textSize = 16f
            gravity = Gravity.END or Gravity.BOTTOM
            setPadding(dp(10), 0, dp(6), dp(2))
        }
        frame.addView(grip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(20)))
        panelScroll = scroll

        val (sw, sh) = screenSize()
        val saved = Prefs.panelRect(this)
        // 폰에서는 세로 사진 줄이 오른쪽에 붙어 있으니, 설정 창은 왼쪽에 두고 오른쪽을 40dp 비운다 (처음 자리)
        val defW = min(sw - dp(8) - dp(40), dp(310))
        val pw = if (saved != null) dp(saved[2]).coerceIn(dp(PANEL_MIN_W), sw) else defW
        val ph = if (saved != null && saved[3] > 0) dp(saved[3]).coerceIn(dp(PANEL_MIN_H), sh) else 0
        // 보스 사진 줄이 화면 아래쪽에 있으면 설정 창은 위에, 위쪽에 있으면 아래에 (처음 자리)
        val stripMid = (stripLp?.y ?: 0) + (strip?.height ?: 0) / 2
        val wantBottom = saved == null && stripMid <= sh / 2
        panelLp = WindowManager.LayoutParams(
            pw,
            if (ph > 0) ph else WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (saved != null) saved[0].coerceIn(-pw / 2, max(0, sw - pw / 2)) else dp(8)
            y = if (saved != null) saved[1].coerceIn(0, max(0, sh - dp(60))) else dp(16)
        }
        applyPanelScrollMode()
        panel = frame
        try { wm?.addView(frame, panelLp) } catch (_: Exception) { panel = null }
        // v5.6: 살짝 나타난다
        frame.alpha = 0f
        frame.animate().alpha(1f).setDuration(POPUP_FADE_IN_MS).start()
        syncEditBar()
        if (wantBottom) frame.post {
            val lp = panelLp ?: return@post
            if (panel !== frame) return@post
            lp.y = max(0, sh - frame.height - dp(16))
            try { wm?.updateViewLayout(frame, lp) } catch (_: Exception) {}
        }

        // 위쪽 줄을 끌어서 옮긴다
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        @SuppressLint("ClickableViewAccessibility")
        val mover = View.OnTouchListener { _, ev ->
            val lp = panelLp ?: return@OnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = ev.rawX; sy = ev.rawY; ox = lp.x; oy = lp.y; true }
                MotionEvent.ACTION_MOVE -> {
                    val (scw, sch) = screenSize()
                    lp.x = (ox + (ev.rawX - sx)).roundToInt().coerceIn(-lp.width / 2, max(0, scw - dp(60)))
                    lp.y = (oy + (ev.rawY - sy)).roundToInt().coerceIn(0, max(0, sch - dp(40)))
                    try { wm?.updateViewLayout(frame, lp) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { savePanelRect(); true }
                else -> false
            }
        }
        header.setOnTouchListener(mover)
        grabText.setOnTouchListener(mover)

        // 오른쪽 아래 ◢ 를 끌어서 크기를 바꾼다
        var gw0 = 0; var gh0 = 0
        grip.setOnTouchListener { _, ev ->
            val lp = panelLp ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = ev.rawX; sy = ev.rawY
                    gw0 = if (lp.width > 0) lp.width else frame.width
                    gh0 = if (lp.height > 0) lp.height else frame.height
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (scw, sch) = screenSize()
                    lp.width = (gw0 + (ev.rawX - sx)).roundToInt().coerceIn(dp(PANEL_MIN_W), scw)
                    lp.height = (gh0 + (ev.rawY - sy)).roundToInt().coerceIn(dp(PANEL_MIN_H), sch)
                    applyPanelScrollMode()
                    try { wm?.updateViewLayout(frame, lp) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { savePanelRect(); true }
                else -> false
            }
        }
        restack()
    }

    /**
     * 창을 쌓는 순서를 바로잡는다 (아래부터: 남은 보스 창 → 설정 창 → 사진 줄 → 버튼).
     * 오버레이 창은 나중에 붙인 것이 위에 그려지므로, 떼었다가 순서대로 다시 붙인다.
     * 사진 줄·버튼이 설정 창에 가려지면 끌 수 없어서 항상 맨 위에 둔다.
     */
    private fun restack() {
        val w = wm ?: return
        fun again(v: View?, lp: WindowManager.LayoutParams?) {
            if (v == null || lp == null) return
            try { w.removeView(v); w.addView(v, lp) } catch (_: Exception) {}
        }
        again(zoneView, zoneLp)
        again(remain, remainLp)
        again(statView, statLp)
        again(statPop, statPopLp)
        again(panel, panelLp)
        again(strip, stripLp)
        again(wheel, wheelLp)
        again(chip, chipLp)
        again(editBar, editBarLp)   // v5.6: [✔ 완료 (저장)] [세부설정] 은 맨 위
    }

    // ── 인식위치 조절 (v3.6) ─────────────────────────────────────

    /** 화면 전체 크기 (상태 표시줄·내비게이션 바까지 — 인식 화면과 같은 기준) */
    private fun realSize(): Pair<Int, Int> {
        val w = wm ?: return screenSize()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = w.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") w.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    /** [인식위치] 누르면 조절 화면이 열리고, 다시 누르면(또는 [완료]) 저장하고 천천히 사라진 뒤 인식을 다시 시작한다 */
    private fun toggleZoneEdit() {
        when {
            zoneView == null -> startZoneEdit()
            zoneFading -> resumeZoneEdit()
            else -> finishZoneEdit(fast = false, save = true)
        }
    }

    private fun startZoneEdit() {
        val w = wm ?: return
        if (editing) setEditing(false)
        val (sw, sh) = realSize()
        val v = ZoneEditView(uiCtx)
        v.load(this, sw > sh)
        v.onChanged = { v.saveAll(this) }
        v.onDone = { finishZoneEdit(fast = false, save = true) }
        val lp = WindowManager.LayoutParams(
            sw, sh, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0; y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        try { w.addView(v, lp) } catch (e: Exception) {
            Bus.log("⚠️ 인식위치 화면을 띄우지 못했습니다: ${e.javaClass.simpleName}: ${e.message}")
            Toast.makeText(this, "인식위치 화면을 열지 못했습니다", Toast.LENGTH_SHORT).show()
            return
        }
        zoneView = v; zoneLp = lp; zoneFading = false
        Bus.zoneEditing = true            // 조절하는 동안 인식은 잠시 쉰다
        restack()                         // 버튼·사진 줄이 박스 위에 오도록
        refreshMenu()
        Bus.log("📐 [인식위치] 조절을 시작합니다. 인식은 잠시 쉽니다. (끝나면 [보스설정 → 인식위치 완료])")
    }

    /** 사라지는 중에 다시 눌렀을 때 — 조절을 이어서 한다 */
    private fun resumeZoneEdit() {
        val v = zoneView ?: return
        zoneFading = false
        v.animate().cancel()
        v.alpha = 1f
        zoneLp?.let { lp ->
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
        }
        refreshMenu()
    }

    /**
     * 인식위치 조절을 끝낸다.
     *   fast=false: 터치를 막고 박스가 천천히 흐려지며 사라진 뒤에 인식을 다시 시작한다
     *   fast=true : 바로 닫고 인식을 다시 시작한다
     */
    private fun finishZoneEdit(fast: Boolean, save: Boolean) {
        val v = zoneView ?: return
        if (save) v.saveAll(this)
        val finish = {
            try { wm?.removeView(v) } catch (_: Exception) {}
            if (zoneView === v) { zoneView = null; zoneLp = null }
            zoneFading = false
            Bus.zoneEditing = false       // 여기서부터 인식을 다시 진행한다
            refreshMenu()
            Bus.log("📐 [인식위치] 저장했습니다. 인식을 다시 시작합니다. (${WatchZones.summary(this)})")
        }
        v.animate().cancel()
        if (fast) { finish(); return }
        zoneFading = true
        zoneLp?.let { lp ->
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
        }
        refreshMenu()
        Toast.makeText(this, "인식위치를 저장했습니다", Toast.LENGTH_SHORT).show()
        v.animate().alpha(0f).setDuration(ZONE_FADE_MS).withEndAction {
            if (zoneFading && zoneView === v) finish()
        }.start()
    }

    /** 세부설정 창을 닫는다 — 평소에는 부드럽게 흐려지며 사라진다 (fast = 바로 떼기: 앱 종료·화면 전환 때) */
    private fun hidePanel(fast: Boolean = false) {
        panelAnim?.cancel(); panelAnim = null
        val p = panel ?: return
        panel = null
        panelScroll = null
        if (fast) {
            p.animate().cancel()
            try { wm?.removeView(p) } catch (_: Exception) {}
        } else fadeRemove(p, panelLp)
        syncEditBar()
    }

    // ── v5.6: 위치조절 중 화면 아래 [✔ 완료 (저장)] [세부설정] ──
    //   인식위치 조절의 [✔ 완료 (저장)] 와 같은 모양. 오른쪽 작은 [세부설정] 을 누르면 세부설정 창이 열리고 닫힌다.
    private var editBar: LinearLayout? = null
    private var editBarLp: WindowManager.LayoutParams? = null
    private var editBarDone: TextView? = null
    private var editBarDetail: TextView? = null

    private fun showEditBar() {
        if (editBar != null) { syncEditBar(); return }
        val bar = LinearLayout(uiCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val done = TextView(uiCtx).apply {
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
            setShadowLayer(dp(2).toFloat(), 0f, 0f, Color.parseColor("#80000000"))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#F216A085"))
                setStroke(dp(1), Color.parseColor("#99FFFFFF"))
            }
            setOnClickListener { finishEditStep() }
        }
        val detail = TextView(uiCtx).apply {
            text = "세부\n설정"
            setTextColor(Color.WHITE); textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 0.9f)
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#F22C3E50"))
                setStroke(dp(1), Color.parseColor("#FF1ABC9C"))
            }
            setOnClickListener { if (panel != null) hidePanel() else showPanel() }
        }
        bar.addView(done, LinearLayout.LayoutParams(dp(200), dp(48)))
        bar.addView(detail, LinearLayout.LayoutParams(dp(50), dp(48)).also { it.marginStart = dp(6) })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(36)
        }
        try { wm?.addView(bar, lp) } catch (_: Exception) { return }
        editBar = bar; editBarLp = lp; editBarDone = done; editBarDetail = detail
        bar.alpha = 0f
        bar.animate().alpha(1f).setDuration(POPUP_FADE_IN_MS).start()
        syncEditBar()
        restack()
    }

    /** 완료 버튼 글자(처음 설정 단계)와 [세부설정] 이 열려 있는지 색으로 맞춘다 */
    private fun syncEditBar() {
        val done = editBarDone ?: return
        when (setupStep) {
            1 -> { done.text = "✔ 완료 (태초 저장)\n다음: 침공"; done.textSize = 13f }
            2 -> { done.text = "✔ 완료 (침공 저장)"; done.textSize = 15f }
            else -> { done.text = "✔ 완료 (저장)"; done.textSize = 15f }
        }
        (editBarDetail?.background as? GradientDrawable)?.setColor(
            Color.parseColor(if (panel != null) "#F21ABC9C" else "#F22C3E50"))
    }

    private fun hideEditBar(fast: Boolean = false) {
        val b = editBar ?: return
        val lp = editBarLp
        editBar = null; editBarLp = null; editBarDone = null; editBarDetail = null
        if (fast) {
            b.animate().cancel()
            try { wm?.removeView(b) } catch (_: Exception) {}
        } else fadeRemove(b, lp)
    }

    // ── 설정 창 크기 (v5.4) ──
    private var panelScroll: ScrollView? = null
    private var panelAnim: android.animation.ValueAnimator? = null

    /** 세로 크기를 정했으면 안쪽 내용은 위아래로 밀어서 본다 (내용만큼이면 그냥 다 보인다) */
    private fun applyPanelScrollMode() {
        val sc = panelScroll ?: return
        val lp = panelLp ?: return
        val want = if (lp.height > 0) LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
                   else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        val cur = sc.layoutParams as? LinearLayout.LayoutParams
        if (cur == null || cur.height != want.height || cur.weight != want.weight) sc.layoutParams = want
    }

    /** [－] [＋] — 설정 창을 바로 작게/크게 (가로·세로 함께, 부드럽게) */
    private fun resizePanelBy(f: Float) {
        val v = panel ?: return
        val lp = panelLp ?: return
        val (sw, sh) = screenSize()
        val w0 = if (lp.width > 0) lp.width else v.width
        val h0 = if (lp.height > 0) lp.height else v.height
        if (w0 <= 0 || h0 <= 0) return
        val w1 = (w0 * f).roundToInt().coerceIn(dp(PANEL_MIN_W), sw)
        val h1 = (h0 * f).roundToInt().coerceIn(dp(PANEL_MIN_H), max(dp(PANEL_MIN_H), sh - dp(16)))
        panelAnim?.cancel()
        lp.height = h0
        applyPanelScrollMode()
        panelAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                val l = panelLp ?: return@addUpdateListener
                if (panel !== v) return@addUpdateListener
                l.width = (w0 + (w1 - w0) * t).roundToInt()
                l.height = (h0 + (h1 - h0) * t).roundToInt()
                try { wm?.updateViewLayout(v, l) } catch (_: Exception) {}
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { savePanelRect() }
            })
            start()
        }
    }

    private fun savePanelRect() {
        val lp = panelLp ?: return
        val v = panel ?: return
        val dens = resources.displayMetrics.density
        val w = if (lp.width > 0) lp.width else v.width
        Prefs.setPanelRect(this, lp.x, lp.y, (w / dens).roundToInt(),
            if (lp.height > 0) (lp.height / dens).roundToInt() else 0)
    }

    // ── 캡처 ─────────────────────────────────────────────────────

    /**
     * 지금 게임 화면을 찍어서 자르기 화면을 연다.
     * 사진 줄과 버튼이 찍히지 않도록 잠깐 숨겼다가 찍는다.
     */
    private fun takeSnapshot() {
        if (!Bus.running) {
            Toast.makeText(this, "먼저 메인 화면에서 '시작'을 눌러 주세요", Toast.LENGTH_SHORT).show()
            return
        }
        if (editing) setEditing(false)
        if (zoneView != null) finishZoneEdit(fast = true, save = true)   // 인식위치 네모가 캡처에 찍히지 않게
        strip?.visibility = View.INVISIBLE
        chip?.visibility = View.INVISIBLE
        main.postDelayed({
            CaptureService.requestSnapshot { bmp ->
                main.post {
                    strip?.visibility = View.VISIBLE
                    chip?.visibility = View.VISIBLE
                    render()
                    if (bmp == null) {
                        Toast.makeText(this, "화면을 찍지 못했습니다. 다시 눌러 주세요", Toast.LENGTH_SHORT).show()
                    } else if (!Prefs.cropRightAway(this)) {
                        // 기본: 저장만 하고 게임에 그대로 머문다 (게임이 튕기지 않게)
                        // 로딩 화면 없이 뒤에서 저장한다. 그동안 [보스설정] 글자가 '캡처중..' 으로 바뀌고,
                        // 끝나면 로비 안내처럼 '캡처 되었습니다.' 를 짧게 띄우고 원래 글자로 돌아간다 (v4.5)
                        val mode = Bus.mode
                        val hint = Bus.activated.lastOrNull()
                        capturing = true
                        chipMain?.text = "캡처중.."
                        Thread {
                            val f = Snaps.save(this, bmp, mode, hint)
                            Backup.saveFullScreen(this, bmp, "캡처")
                            val n = Snaps.count(this)
                            bmp.recycle()
                            main.post {
                                capturing = false
                                if (f != null) {
                                    // 버튼 글자: 캡처중.. → 저장됨 (1.5초) → 원래 글자 (v4.9)
                                    flashChip("저장됨")
                                    Bus.log("📸 캡처를 저장했습니다 (캡처함 ${n}장). 판이 끝나면 메인 화면 [📸 캡처함] 에서 잘라 등록하세요.")
                                } else {
                                    refreshMenu()
                                    Toast.makeText(this, "캡처를 저장하지 못했습니다", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }.start()
                    } else {
                        // 화면은 이미 찍혔으니 이제 안내를 띄워도 사진에 안 들어간다
                        showLoading("캡처 준비 중…")
                        try {
                            CropActivity.pendingBitmap = bmp
                            val it = Intent(this, CropActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                .putExtra(CropActivity.EXTRA_FROM_MEMORY, true)
                                .putExtra(CropActivity.EXTRA_MODE, Bus.mode.key)
                            // 게임이 다른 화면(뮤뮤 탭)에 있으면 자르기 화면도 그 화면에 연다
                            val opened = if (shownDisplay > 0) try {
                                startActivity(it, android.app.ActivityOptions.makeBasic()
                                    .setLaunchDisplayId(shownDisplay).toBundle()); true
                            } catch (_: Exception) { false } else false
                            if (!opened) startActivity(it)
                        } catch (e: Exception) {
                            hideLoading()
                            Bus.log("⚠️ 자르기 화면을 열지 못했습니다: ${e.message}")
                        }
                    }
                }
            }
        }, 250)
    }

    // ── 로비·모드 전환 알림 (화면 가운데 조금 아래, 2.5초) ─────────

    // v3.2 — 로비·모드 전환·자동 멈춤 안내는 [보스리셋] 을 눌렀을 때와 같은 토스트(검은 반투명 + 앱 아이콘 + 글자)로 통일
    private var noticeToast: Toast? = null

    private fun showNotice(text: String) {
        hideNotice()
        val t = Toast.makeText(this, text.replace("\n", " "), Toast.LENGTH_SHORT)
        noticeToast = t
        t.show()
    }

    private fun hideNotice() {
        noticeToast?.cancel()
        noticeToast = null
    }

    // ── '캡처 준비 중…' 안내 (화면 가운데) ───────────────────────

    private var loading: View? = null
    private val hideLoadingRunnable = Runnable { hideLoading() }

    private fun showLoading(text: String, spinner: Boolean = true) {
        hideLoading()
        val box = LinearLayout(uiCtx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(22), dp(28), dp(22))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#E6101A24"))
                setStroke(dp(1), Color.parseColor("#991ABC9C"))
            }
        }
        if (spinner) box.addView(android.widget.ProgressBar(uiCtx).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#1ABC9C"))
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        box.addView(TextView(uiCtx).apply {
            this.text = text
            setTextColor(Color.WHITE); textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }
        try { wm?.addView(box, lp); loading = box } catch (_: Exception) {}
        box.alpha = 0f
        box.animate().alpha(1f).setDuration(150).start()
        // 혹시 자르기 화면이 안 열려도 5초 뒤에는 닫는다
        main.removeCallbacks(hideLoadingRunnable)
        main.postDelayed(hideLoadingRunnable, 5000)
    }

    private fun hideLoading(fast: Boolean = false) {
        main.removeCallbacks(hideLoadingRunnable)
        val v = loading ?: return
        loading = null
        if (fast) { v.animate().cancel(); try { wm?.removeView(v) } catch (_: Exception) {} }
        else fadeRemove(v, null)   // v5.6: 부드럽게 사라진다
    }

    // ── 그리기 ───────────────────────────────────────────────────

    /**
     * 사진이 한 줄에 다 안 들어가 둘째 줄이 생길 때, 화면 가장자리 쪽이면
     * 창을 안쪽으로 옮겨서 줄이 화면 안쪽으로 늘어나게 한다. 그 옮긴 거리(px).
     */
    private var wrapShift = 0

    private fun render() {
        applyChipScale()
        applyStripTouchMode()
        refreshMenu()
        syncLayoutMode()
        syncStripToGameArea()
        syncRemain()
        syncStat()
        syncWheel()
        syncStatPop()
        val v = strip ?: return
        val lp = stripLp ?: return
        // [음성만] 이면 보스 사진을 숨긴다 (위치조절 중에는 예시를 보여 준다)
        val showAll = Prefs.overlayShowAll(this) && !Prefs.voiceOnly(this)
        val showSpecial = Prefs.showSpecial(this)

        // 흐려지는 중에 보스가 인식되면 예시는 바로 걷는다
        if (fadingPreview && Bus.activated.isNotEmpty()) cancelPreviewFade()
        // 위치조절 중에는 인식된 보스 수와 상관없이 전체 예시 11장을 보여 준다 (보스 수는 완료하면 그대로 돌아온다)
        val showPreview = editing || fadingPreview
        // 예시: 태초 = 태초 보스 8마리, 침공 = 침공 보스 11마리(특수보스 포함) (v4.9)
        val src = if (showPreview) (if (Prefs.layoutInv) PREVIEW else PREVIEW_NORMAL) else Bus.activated

        val items = ArrayList<BossStripView.Item>()
        for (b in src) {
            val sp = BossCatalog.isSpecial(b)
            if (sp && !showSpecial) continue
            items.add(BossStripView.Item(b, sp))
        }

        val vertical = Prefs.overlayVertical(this)
        val (sw, sh) = screenSize()
        val lenDp = Prefs.overlayLengthDp(this)
        // 크기를 조절하는 동안(liveD/liveLen)에는 저장값 대신 지금 그리는 값을 쓴다
        val avail = if (liveLen > 0) liveLen else if (lenDp > 0) dp(lenDp) else {
            if (vertical) sh - max(0, lp.y) - dp(24) else sw - max(0, lp.x) - dp(8)
        }
        // 첫 줄의 자리(줄바꿈으로 옮기기 전) 가 화면 오른쪽(아래쪽) 절반에 있으면 줄을 안쪽(왼쪽·위쪽)으로 늘린다
        val maxD = if (liveD > 0) liveD else dp(Prefs.overlayMaxDp(this))
        val anchor = if (vertical) lp.x + wrapShift else lp.y + wrapShift
        val reverse = if (vertical) anchor + maxD / 2 > sw / 2 else anchor + maxD / 2 > sh / 2
        v.update(
            items = if (showAll || showPreview) items else emptyList(),
            vertical = vertical,
            maxD = maxD,
            lengthPx = max(dp(60), avail),
            shrink = Prefs.autoShrink(this),
            editing = editing,
            highlightLast = !showPreview && Bus.activated.isNotEmpty(),
            reverseLines = reverse
        )
        val newShift = if (reverse) v.extraAcross() else 0
        if (newShift != wrapShift) {
            if (!skipShiftAdjust) {
                if (vertical) lp.x += wrapShift - newShift else lp.y += wrapShift - newShift
            }
            wrapShift = newShift
        }
        // v5.8: 회전 스타일이면 사진 줄은 숨긴다
        v.visibility = if (Prefs.circleStyle(this) || ((items.isEmpty() || !showAll) && !showPreview)) View.GONE else View.VISIBLE
        applyBossOpacity()
        try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
    }

    /** 보스흐림설정 값을 보스 사진 줄과 남은 보스 4마리 창에 반영한다 */
    private fun applyBossOpacity() {
        val a = Prefs.bossOpacity(this) / 100f
        // 흐려지는 중에는 애니메이션이 투명도를 맡는다
        if (!fadingPreview) strip?.let { if (it.alpha != a) it.alpha = a }
        remain?.let { if (!remainFadeRunning && it.alpha != a) it.alpha = a }
        statView?.let { if (!statFadeRunning && it.alpha != a) it.alpha = a }
        wheel?.let { if (it.alpha != a) it.alpha = a }
    }

    // ── 남은 보스 4마리 (80R 예상) 창 ───────────────────────────────
    //
    // 침공에서 70R 보스가 나와 남은 후보가 4마리가 되면 CaptureService 가 Bus.remaining 에 담는다.
    // 평소에는 터치를 통과시키고(게임을 가리지 않음), [위치조절] 중에는 예시 4마리를 보여 주며
    // 끌어서 옮기고 파란 점 8개로 가로·세로 크기를 자유롭게 바꿀 수 있다.
    // 크기에 따라 사진이 가로 한 줄 → 2×2 → 세로 한 줄로 부드럽게 다시 배치된다.

    private var remainShownItems: List<String> = emptyList()
    private var remainShownEditing = false

    /** 조절 화면에서 보여 줄 예시 (실제 후보가 없을 때) */
    // 태초는 80R 확정 보스 1마리, 침공은 예상보스 4마리 (v4.9)
    private fun remainSample(): List<String> =
        if (Prefs.layoutInv) listOf("그런트", "샤먼", "매지션", "사신") else listOf("나하투")

    private fun syncRemain() {
        val real = Bus.remaining
        // [음성만] 이면 사진은 띄우지 않는다 (음성은 CaptureService 가 그대로 읽어 준다)
        // v4.1: 태초 80R 안내(sticky)는 자기 스위치를 따른다
        val featureOn = if (Bus.remainingSticky && real.isNotEmpty()) Prefs.normal80Enabled(this)
                else Prefs.remainEnabled(this)
        val want = featureOn &&
                ((real.isNotEmpty() && !Prefs.voiceOnly(this)) || editing)
        if (!want) {
            // [위치조절] 을 끝냈을 때 예시만 보이던 창은 뚝 사라지지 않고 천천히 흐려진다 (보스 사진 줄과 같은 2초)
            val ev = remain
            if (ev != null && remainShownEditing && !remainFadeRunning) {
                remainFadeRunning = true
                remainShownEditing = false
                ev.update(remainShownItems, false)
                applyRemainTouchMode()
                ev.animate().cancel()
                ev.animate().alpha(0f).setDuration(PREVIEW_FADE_MS).withEndAction {
                    if (remainFadeRunning) removeRemain()
                }.start()
            } else if (!remainFadeRunning) removeRemain()
            return
        }
        val items = if (real.isNotEmpty()) real else remainSample()
        var created = false
        if (remain == null) { buildRemain(); created = true }
        val v = remain ?: return
        if (created || items != remainShownItems || editing != remainShownEditing) {
            remainShownItems = items; remainShownEditing = editing
            v.label = if (Prefs.layoutInv) "80R예상보스" else "80R확정보스"
            v.update(items, editing)
            applyRemainTouchMode()
        }
        if (created) applyBossOpacity()
        if (created && editing) restack()
        // v4.1: 사라질 때 부드럽게 흐려진다 (조절 중에는 흐리지 않는다)
        if (Bus.remainingFading && !editing) {
            if (!remainFadeRunning) {
                remainFadeRunning = true
                v.animate().cancel()
                v.animate().alpha(0f).setDuration(Bus.REMAIN_FADE_MS).start()
            }
        } else if (remainFadeRunning) {
            remainFadeRunning = false
            v.animate().cancel()
            v.alpha = Prefs.bossOpacity(this) / 100f
        }
    }

    private var remainFadeRunning = false

    private fun remainFlags(): Int = if (editing) editFlags else normalFlags

    /** 평소엔 사진 위도 게임이 눌리게(터치 통과), 조절 중에만 터치를 받는다 */
    private fun remainAlpha(): Float = if (editing || useA11yWin) 1f else 0.8f

    private fun applyRemainTouchMode() {
        val lp = remainLp ?: return
        val f = remainFlags(); val a = remainAlpha()
        if (lp.flags == f && lp.alpha == a) return
        lp.flags = f; lp.alpha = a
        try { wm?.updateViewLayout(remain, lp) } catch (_: Exception) {}
    }

    // 창 위치·크기의 '지금 값'과 '목표 값' (px) — 목표를 향해 부드럽게 따라간다
    private var rmX = 0f; private var rmY = 0f; private var rmW = 0f; private var rmH = 0f
    private var rmTx = 0f; private var rmTy = 0f; private var rmTw = 0f; private var rmTh = 0f
    private var rmTickPosted = false

    @SuppressLint("ClickableViewAccessibility")
    private fun buildRemain() {
        val v = RemainView(uiCtx)
        remain = v
        val (sw, sh) = screenSize()
        val saved = Prefs.remainRect(this)
        val w: Int; val h: Int; val x: Int; val y: Int
        if (saved != null) {
            x = saved[0]; y = saved[1]; w = dp(saved[2]); h = dp(saved[3])
        } else if (Prefs.layoutInv) {
            // 침공: 처음에는 화면 위쪽 가운데에 2×2 (위 2마리 · 아래 2마리), 사진은 조금 크게 (한 장 68dp)
            w = dp(2 * 68 + 3 + 20); h = dp(2 * 68 + 3 + 20 + 25)
            x = max(0, (sw - w) / 2); y = (sh * 0.18f).toInt()
        } else {
            // 태초: 80R 확정 보스 1마리 — 화면 위쪽 가운데에 한 장 (80dp) (v4.9)
            w = dp(80 + 20); h = dp(80 + 20 + 25)
            x = max(0, (sw - w) / 2); y = (sh * 0.18f).toInt()
        }
        val minW = dp(56); val minH = dp(56)
        val cw = w.coerceIn(minW, sw); val ch = h.coerceIn(minH, sh)
        remainLp = WindowManager.LayoutParams(
            cw, ch, overlayType(), remainFlags(), PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x.coerceIn(-cw / 2, max(0, sw - cw / 2)); this.y = y.coerceIn(0, max(0, sh - ch / 2))
            alpha = remainAlpha()
        }
        remainLp?.let {
            rmX = it.x.toFloat(); rmY = it.y.toFloat(); rmW = it.width.toFloat(); rmH = it.height.toFloat()
            rmTx = rmX; rmTy = rmY; rmTw = rmW; rmTh = rmH
        }

        var handle = 0
        var sx = 0f; var sy = 0f
        var ox = 0f; var oy = 0f; var w0 = 0f; var h0 = 0f
        v.setOnTouchListener { _, ev ->
            val lp = remainLp ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    handle = v.hitHandle(ev.x, ev.y)
                    sx = ev.rawX; sy = ev.rawY
                    // 아직 목표로 가는 중이면 그 목표를 기준으로 이어서 조절한다
                    ox = rmTx; oy = rmTy; w0 = rmTw; h0 = rmTh
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - sx; val dy = ev.rawY - sy
                    val (scw, sch) = screenSize()
                    if (handle == 0) {
                        // 이동은 손가락에 딱 붙어서 따라온다
                        rmTx = ox + dx; rmTy = oy + dy
                        rmX = rmTx; rmY = rmTy
                        lp.x = rmX.roundToInt(); lp.y = rmY.roundToInt()
                        try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
                    } else {
                        val k = RESIZE_DAMPING
                        var nw = w0; var nh = h0
                        if ((handle and BossStripView.H_RIGHT) != 0) nw = w0 + dx * k
                        if ((handle and BossStripView.H_LEFT) != 0) nw = w0 - dx * k
                        if ((handle and BossStripView.H_BOTTOM) != 0) nh = h0 + dy * k
                        if ((handle and BossStripView.H_TOP) != 0) nh = h0 - dy * k
                        nw = nw.coerceIn(minW.toFloat(), scw.toFloat())
                        nh = nh.coerceIn(minH.toFloat(), sch.toFloat())
                        // 반대편 모서리는 제자리에 둔다
                        rmTw = nw; rmTh = nh
                        rmTx = if ((handle and BossStripView.H_LEFT) != 0) ox + (w0 - nw) else ox
                        rmTy = if ((handle and BossStripView.H_TOP) != 0) oy + (h0 - nh) else oy
                        ensureRemainTick()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (handle != 0) ensureRemainTick()
                    // 손을 떼면 지금(목표) 위치·크기를 저장한다
                    val dens = resources.displayMetrics.density
                    Prefs.setRemainRect(this, rmTx.roundToInt(), rmTy.roundToInt(),
                        (rmTw / dens).roundToInt(), (rmTh / dens).roundToInt())
                    handle = 0
                    true
                }
                else -> false
            }
        }
        try {
            wm?.addView(v, remainLp)
        } catch (e: Exception) {
            remain = null; remainLp = null
            Bus.log("⚠️ 남은 보스 창을 띄우지 못했습니다: ${e.javaClass.simpleName}")
        }
    }

    private fun ensureRemainTick() {
        if (rmTickPosted) return
        rmTickPosted = true
        main.post(remainTick)
    }

    /** 창 크기를 목표 크기로 조금씩 다가가게 한다 (뚝 바뀌지 않고 부드럽게) */
    private val remainTick = object : Runnable {
        override fun run() {
            rmTickPosted = false
            val v = remain ?: return
            val lp = remainLp ?: return
            fun step(c: Float, t: Float): Float {
                val n = c + (t - c) * RESIZE_EASE
                return if (kotlin.math.abs(t - n) < 0.6f) t else n
            }
            rmX = step(rmX, rmTx); rmY = step(rmY, rmTy)
            rmW = step(rmW, rmTw); rmH = step(rmH, rmTh)
            lp.x = rmX.roundToInt(); lp.y = rmY.roundToInt()
            lp.width = rmW.roundToInt(); lp.height = rmH.roundToInt()
            try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
            if (rmX != rmTx || rmY != rmTy || rmW != rmTw || rmH != rmTh) {
                rmTickPosted = true
                main.postDelayed(this, 16)
            }
        }
    }

    private fun removeRemain() {
        main.removeCallbacks(remainTick); rmTickPosted = false
        remain?.let { it.animate().cancel(); try { wm?.removeView(it) } catch (_: Exception) {} }
        remain = null; remainLp = null; remainFadeRunning = false
        remainShownItems = emptyList(); remainShownEditing = false
    }

    // ── 능력치 창 (v5.3) ─────────────────────────────────────────
    //
    // 방깍 · 공증 · 공속 · 마법회복 아이콘과 지금 숫자. 80R 예상보스 창처럼 [위치조절] 에서 옮기고 점 8개로 크기를 바꾼다.
    //   • 보스가 처음 인식되거나 능력치를 읽으면 나타난다 · 로비가 인식되면 (보스 초기화처럼) 사라진다
    //   • [위치조절] 을 끝냈을 때 예시만 보이던 창은 천천히 흐려지며 사라진다
    //   • 평소에는 터치를 통과시킨다 (게임을 가리지 않음)

    private var statShownEditing = false
    private var statFadeRunning = false
    private var stX = 0f; private var stY = 0f; private var stW = 0f; private var stH = 0f
    private var stTx = 0f; private var stTy = 0f; private var stTw = 0f; private var stTh = 0f
    private var stTickPosted = false

    private fun syncStat() {
        val on = Prefs.statEnabled(this) && Prefs.statShow(this)
        val hasData = Bus.stats.isNotEmpty() || Bus.activated.isNotEmpty()
        val want = on && ((hasData && !Bus.lobby && !Prefs.voiceOnly(this)) || editing)
        if (!want) {
            val ev = statView
            if (ev != null && statShownEditing && !statFadeRunning && on) {
                // [위치조절] 을 끝냈는데 보여 줄 숫자가 없으면 예시가 2초 동안 천천히 흐려지며 사라진다
                statFadeRunning = true
                statShownEditing = false
                ev.update(StatView.SAMPLE, false, 0L)
                applyStatTouchMode()
                ev.animate().cancel()
                ev.animate().alpha(0f).setDuration(PREVIEW_FADE_MS).withEndAction {
                    if (statFadeRunning) removeStat()
                }.start()
            } else if (!statFadeRunning) removeStat()
            return
        }
        // 흐려지는 중에 진짜 숫자가 오면 다시 또렷하게
        if (statFadeRunning) {
            statFadeRunning = false
            statView?.let { it.animate().cancel(); it.alpha = Prefs.bossOpacity(this) / 100f }
        }
        var created = false
        if (statView == null) { buildStat(); created = true }
        val v = statView ?: return
        val values = if (editing && Bus.stats.isEmpty()) StatView.SAMPLE else Bus.stats
        statShownEditing = editing
        v.update(values, editing, Bus.statCrashAt + STAT_CRASH_RED_MS,
            StatTiers.ALL.associate { it.key to Prefs.statGoal(this, it) })
        applyStatTouchMode()
        if (created) applyBossOpacity()
        if (created && editing) restack()
    }

    private fun statFlags(): Int = if (editing) editFlags else normalFlags

    private fun statWinAlpha(): Float = if (editing || useA11yWin) 1f else 0.8f

    private fun applyStatTouchMode() {
        val lp = statLp ?: return
        val f = statFlags(); val a = statWinAlpha()
        if (lp.flags == f && lp.alpha == a) return
        lp.flags = f; lp.alpha = a
        try { wm?.updateViewLayout(statView, lp) } catch (_: Exception) {}
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildStat() {
        val v = StatView(uiCtx)
        statView = v
        val (sw, sh) = screenSize()
        val saved = Prefs.statRect(this)
        val w: Int; val h: Int; val x: Int; val y: Int
        if (saved != null) {
            x = saved[0]; y = saved[1]; w = dp(saved[2]); h = dp(saved[3])
        } else {
            // 처음(또는 한 번도 안 옮김): 침공 80R 예상보스 창 바로 아래, 가운데 맞춤 — 가로 한 줄 (한 칸 46dp) (v5.4)
            w = dp(4 * 46 + 3 * 4 + 20); h = dp((46 * StatView.CELL_H).toInt() + 20 + 25)
            val r = Prefs.remainRectFor(this, true)
            val rw: Int; val rh: Int; val rx: Int; val ry: Int
            if (r != null) {
                rx = r[0]; ry = r[1]; rw = dp(r[2]); rh = dp(r[3])
            } else {
                // 80R 예상보스 창의 처음 자리와 같은 계산 (buildRemain)
                rw = dp(2 * 68 + 3 + 20); rh = dp(2 * 68 + 3 + 20 + 25)
                rx = max(0, (sw - rw) / 2); ry = (sh * 0.18f).toInt()
            }
            x = (rx + rw / 2 - w / 2).coerceIn(0, max(0, sw - w))
            y = (ry + rh - dp(6)).coerceIn(0, max(0, sh - h))
        }
        val minW = dp(56); val minH = dp(56)
        val cw = w.coerceIn(minW, sw); val ch = h.coerceIn(minH, sh)
        statLp = WindowManager.LayoutParams(
            cw, ch, overlayType(), statFlags(), PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x.coerceIn(-cw / 2, max(0, sw - cw / 2)); this.y = y.coerceIn(0, max(0, sh - ch / 2))
            alpha = statWinAlpha()
        }
        statLp?.let {
            stX = it.x.toFloat(); stY = it.y.toFloat(); stW = it.width.toFloat(); stH = it.height.toFloat()
            stTx = stX; stTy = stY; stTw = stW; stTh = stH
        }

        var handle = 0
        var sx = 0f; var sy = 0f
        var ox = 0f; var oy = 0f; var w0 = 0f; var h0 = 0f
        v.setOnTouchListener { _, ev ->
            val lp = statLp ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    handle = v.hitHandle(ev.x, ev.y)
                    sx = ev.rawX; sy = ev.rawY
                    ox = stTx; oy = stTy; w0 = stTw; h0 = stTh
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - sx; val dy = ev.rawY - sy
                    val (scw, sch) = screenSize()
                    if (handle == 0) {
                        stTx = ox + dx; stTy = oy + dy
                        stX = stTx; stY = stTy
                        lp.x = stX.roundToInt(); lp.y = stY.roundToInt()
                        try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
                    } else {
                        val k = RESIZE_DAMPING
                        var nw = w0; var nh = h0
                        if ((handle and BossStripView.H_RIGHT) != 0) nw = w0 + dx * k
                        if ((handle and BossStripView.H_LEFT) != 0) nw = w0 - dx * k
                        if ((handle and BossStripView.H_BOTTOM) != 0) nh = h0 + dy * k
                        if ((handle and BossStripView.H_TOP) != 0) nh = h0 - dy * k
                        nw = nw.coerceIn(minW.toFloat(), scw.toFloat())
                        nh = nh.coerceIn(minH.toFloat(), sch.toFloat())
                        stTw = nw; stTh = nh
                        stTx = if ((handle and BossStripView.H_LEFT) != 0) ox + (w0 - nw) else ox
                        stTy = if ((handle and BossStripView.H_TOP) != 0) oy + (h0 - nh) else oy
                        ensureStatTick()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (handle != 0) ensureStatTick()
                    val dens = resources.displayMetrics.density
                    Prefs.setStatRect(this, stTx.roundToInt(), stTy.roundToInt(),
                        (stTw / dens).roundToInt(), (stTh / dens).roundToInt())
                    handle = 0
                    true
                }
                else -> false
            }
        }
        try {
            wm?.addView(v, statLp)
        } catch (e: Exception) {
            statView = null; statLp = null
            Bus.log("⚠️ 능력치 창을 띄우지 못했습니다: ${e.javaClass.simpleName}")
        }
    }

    private fun ensureStatTick() {
        if (stTickPosted) return
        stTickPosted = true
        main.post(statTick)
    }

    /** 창 크기를 목표 크기로 조금씩 다가가게 한다 (부드럽게) */
    private val statTick = object : Runnable {
        override fun run() {
            stTickPosted = false
            val v = statView ?: return
            val lp = statLp ?: return
            fun step(c: Float, t: Float): Float {
                val n = c + (t - c) * RESIZE_EASE
                return if (kotlin.math.abs(t - n) < 0.6f) t else n
            }
            stX = step(stX, stTx); stY = step(stY, stTy)
            stW = step(stW, stTw); stH = step(stH, stTh)
            lp.x = stX.roundToInt(); lp.y = stY.roundToInt()
            lp.width = stW.roundToInt(); lp.height = stH.roundToInt()
            try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
            if (stX != stTx || stY != stTy || stW != stTw || stH != stTh) {
                stTickPosted = true
                main.postDelayed(this, 16)
            }
        }
    }

    // ── v5.8: 회전 스타일 보스 사진 (v6.0: + 겹침 스타일 · 상자) ─────────────────────
    //
    //   • 지금 보스 = 가운데 큰 원. 지난 보스는 위로 한 칸씩 (회전: 작아지고 흐려짐 · 겹침: 같은 크기로 겹침).
    //   • 4번째 보스부터 위·아래 개수를 맞추려고, 오래된 보스가 돌아서 아래쪽에서 나타나 올라온다.
    //   • 가운데 바로 아래: 80R 예상(침공 · 4마리를 알릴 때 가장 확률이 높은 보스) / 80R 확정(태초), 그 아래 지금 시공보스.
    //   • 평소에는 손가락이 통과한다 (게임을 가리지 않음).
    //   • v6.0 [위치조절] 에서 상자를 끌어 옮기고, 네 모서리 점으로 크기 · 모양을 바꾼다.
    //     세로가 길면 세로 줄 · 가로가 길면 가로 줄 (두 줄은 없음). 원 크기 = 상자 두께, 보이는 칸 = 상자 길이,
    //     겹침 = [세부설정] 겹침 정도 막대.
    //   • 판이 끝나면 아래 원부터 위로 차례차례 흐려지며 사라진다.
    //   • 상자는 모드(태초/침공)마다, 세로/가로 화면마다 따로 기억한다.
    private var wheel: BossWheelView? = null
    private var wheelLp: WindowManager.LayoutParams? = null

    private fun stackOn(): Boolean = Prefs.stackStyle(this)
    private fun wheelPad(): Float = dp(BossWheelView.PAD_DP.toInt()).toFloat()
    private fun wheelOverlap(): Int = Prefs.wheelOverlap(this, stackOn())

    /**
     * 상자 (화면 px). 저장값이 없으면 예전 가운데 자리 · 가운데 원 크기(있으면)로 만들고,
     * 그것도 없으면 게임 화면 오른쪽 끝 · 위에서 40% 에 [칸 수] 가 다 들어가는 세로 상자.
     */
    private fun wheelBox(): RectF {
        val (sw, sh) = screenSize()
        Prefs.wheelBox(this, sw > sh)?.let { b -> return RectF(b[0] * sw, b[1] * sh, b[2] * sw, b[3] * sh) }
        val base = dp(Prefs.wheelSizeDp(this)).toFloat()
        val pad = wheelPad()
        val w = base + 2f * pad
        val h = WheelGeom.lengthFor(stackOn(), base, pad, wheelOverlap(), Prefs.wheelSlots(this))
        val c = Prefs.wheelPos(this, sw > sh)?.let { Pair(it[0] * sw, it[1] * sh) } ?: run {
            val right = Bus.gameArea?.let { it[1] * sw } ?: sw.toFloat()
            Pair(right - w / 2f - dp(10), sh * 0.40f)
        }
        return RectF(c.first - w / 2f, c.second - h / 2f, c.first + w / 2f, c.second + h / 2f)
    }

    private fun saveWheelBox(b: RectF) {
        val (sw, sh) = screenSize()
        Prefs.setWheelBox(this, floatArrayOf(b.left / sw, b.top / sh, b.right / sw, b.bottom / sh), sw > sh)
    }

    /** 상자 둘레 여백 — 모서리 점 · 나타나고 사라지는 움직임이 잘리지 않게 */
    private fun wheelMargin(b: RectF): Float = dp(16) + WheelGeom.base(b.width(), b.height(), wheelPad()) * 0.45f

    /** 지금 상자에 들어가는 칸 수 (최대 [칸 수]) */
    private fun wheelMaxSide(): Int {
        val b = wheelBox()
        return WheelGeom.compute(stackOn(), b.width(), b.height(), wheelPad(), wheelOverlap(), Prefs.wheelSlots(this)).nfit
    }

    private fun wheelFlags(): Int = if (editing) editFlags else normalFlags

    /** 평소엔 손가락 통과 — 일반 오버레이는 Android 12 부터 0.8 이하여야 아래(게임)로 터치가 간다 */
    private fun wheelWinAlpha(): Float = if (editing || useA11yWin) 1f else 0.8f

    private fun applyWheelTouchMode() {
        val lp = wheelLp ?: return
        val f = wheelFlags(); val a = wheelWinAlpha()
        if (lp.flags == f && lp.alpha == a) return
        lp.flags = f; lp.alpha = a
        try { wm?.updateViewLayout(wheel, lp) } catch (_: Exception) {}
    }

    /** 창 크기 · 자리를 지금 상자에 맞춘다 (창 = 상자 + 둘레 여백) */
    private fun layoutWheel() {
        val v = wheel ?: return
        val lp = wheelLp ?: return
        val b = wheelBox()
        val m = wheelMargin(b)
        v.setBox(stackOn(), b.width(), b.height(), m, wheelOverlap(), Prefs.wheelSlots(this))
        val w = (b.width() + 2f * m).roundToInt(); val h = (b.height() + 2f * m).roundToInt()
        val x = (b.left - m).roundToInt(); val y = (b.top - m).roundToInt()
        if (lp.width == w && lp.height == h && lp.x == x && lp.y == y) return
        lp.width = w; lp.height = h; lp.x = x; lp.y = y
        try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
    }

    /**
     * 인식된 보스 순서 → 회전 스타일 자리.
     *   • 메인보스는 나온 순서대로 10R, 20R … · 침공 히든보스는 '히든' (v5.9: 이 글씨는 가운데 큰 원에만 보인다)
     *   • 시공보스(침공특수보스)는 마지막으로 나온 1마리만 — '시공'
     *   • 80R 칸: 침공은 메인보스 7마리(70R)일 때 '예상'보스, 태초는 '확정' 보스(60R 보스 뒤 ~ 80R 보스 전)
     */
    private fun wheelPlanFor(order: List<String>, inv: Boolean, r80: String?, r80Confirmed: Boolean): List<WheelPlan.Slot> {
        val mode = if (inv) GameMode.INVASION else GameMode.NORMAL
        val ring = ArrayList<WheelPlan.Item>()
        var special: WheelPlan.Item? = null
        var mains = 0
        val seen = HashMap<String, Int>()
        for (b in order) {
            val n = (seen[b] ?: 0) + 1; seen[b] = n
            val key = "$b#$n"
            when {
                BossCatalog.isSpecial(b) -> {
                    // v5.9: 시공보스는 '시공' 글씨만 (라운드 숫자는 가운데 큰 원에만) — 마지막으로 나온 1마리
                    special = WheelPlan.Item(key, b, "시공")
                }
                BossCatalog.isInvasionHidden(b, mode) -> ring.add(WheelPlan.Item(key, b, "히든"))
                else -> { mains++; ring.add(WheelPlan.Item(key, b, "${mains * 10}R")) }
            }
        }
        val r80Item = r80?.let { b ->
            val showIt = if (r80Confirmed) !inv && mains in 6..7 else inv && mains == 7
            if (showIt && b !in order) WheelPlan.Item("r80:$b", b, if (r80Confirmed) "확정" else "예상") else null
        }
        return WheelPlan.plan(ring, r80Item, special, max(1, wheelMaxSide()))
    }

    /** 위치조절 때 보여 줄 예시 — 칸이 다 차도록 (침공 70R · 태초 70R 무렵) */
    private fun wheelSample(inv: Boolean): List<WheelPlan.Slot> =
        if (inv) wheelPlanFor(listOf("그런트", "윔", "거대 전기로봇", "닥터", "샤먼", "매지션", "악마 모노폴리", "콜디스트", "사신"),
            true, "쿨타임", false)
        else wheelPlanFor(listOf("그런트", "윔", "나하투", "콜디스트", "샤먼", "반파이어", "매지션"), false, "블랑카", true)

    private fun syncWheel() {
        val styleOn = Prefs.circleStyle(this)
        val showPics = Prefs.overlayShowAll(this) && !Prefs.voiceOnly(this)
        val real = Bus.activated
        val want = styleOn && (editing || (showPics && real.isNotEmpty()))
        if (!want) {
            val v = wheel ?: return
            if (v.sweeping) return
            if (v.hasContent) {
                // 판이 끝남 · 위치조절 끝(예시만 있었음) · 사진 숨김 → 아래 원부터 위로 흐려지며 사라진다
                v.editing = false
                applyWheelTouchMode()
                v.sweepOut { if (wheel === v && !v.hasContent) removeWheel() }
            } else removeWheel()
            return
        }
        var created = false
        if (wheel == null) { buildWheel(); created = true }
        val v = wheel ?: return
        v.editing = editing
        // v5.9: 가운데 큰 원 테두리 색 — 태초 초록 · 침공 주황 (위치조절 중에는 지금 고르는 모드)
        val invNow = if (editing) Prefs.layoutInv else Bus.mode == GameMode.INVASION
        v.centerColor = if (invNow) WHEEL_INV_COLOR else WHEEL_NORMAL_COLOR
        layoutWheel()
        val slots = if (editing) wheelSample(Prefs.layoutInv)
            else wheelPlanFor(real, Bus.mode == GameMode.INVASION, Bus.wheel80, Bus.wheel80Confirmed)
        v.update(slots)
        applyWheelTouchMode()
        if (created) { applyBossOpacity(); restack() }
    }

    /**
     * v5.9: 그 보스의 위험 경보까지 남은 비율 — 가운데 큰 원 테두리가 이만큼 남는다.
     *   1 = 방금 시작 · 0 = 경보가 울림 · -1 = 경보 타이머 없음(테두리 꽉 참)
     * 타이머는 0.5초마다 알려 오므로 그 사이는 배속만큼 흘렀다고 보고 이어 그린다 (최대 1.5초까지만).
     */
    private fun wheelWarnLeft(boss: String): Float {
        if (editing) return 0.65f   // 위치조절 예시
        val r = Bus.warnRings[boss] ?: return -1f
        if (r.done) return 0f
        if (r.base <= 0.0) return -1f
        val dt = (android.os.SystemClock.elapsedRealtime() - r.atT).coerceIn(0L, WARN_EXTRAP_MS) / 1000.0
        return ((r.base - r.progress - dt * r.speed) / r.base).coerceIn(0.0, 1.0).toFloat()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildWheel() {
        val v = BossWheelView(uiCtx)
        v.warnLeft = { b -> wheelWarnLeft(b) }
        val b0 = wheelBox()
        val m0 = wheelMargin(b0)
        v.setBox(stackOn(), b0.width(), b0.height(), m0, wheelOverlap(), Prefs.wheelSlots(this))
        val lp = WindowManager.LayoutParams((b0.width() + 2f * m0).roundToInt(), (b0.height() + 2f * m0).roundToInt(),
            overlayType(), wheelFlags(), PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (b0.left - m0).roundToInt(); y = (b0.top - m0).roundToInt()
            alpha = wheelWinAlpha()
        }
        // 위치조절 중에만: 상자 안을 끌면 이동, 네 모서리 점을 끌면 그 반대쪽 모서리를 붙잡고 크기 · 모양이 바뀐다
        var grab = -1            // 0~3 모서리 · 4 이동
        var sx = 0f; var sy = 0f
        var start = RectF()
        v.setOnTouchListener { _, ev ->
            if (!editing) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val c = v.hitCorner(ev.x, ev.y)
                    grab = if (c >= 0) c else 4
                    sx = ev.rawX; sy = ev.rawY
                    start = wheelBox()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (grab < 0) return@setOnTouchListener true
                    val dx = ev.rawX - sx; val dy = ev.rawY - sy
                    val (sw, sh) = screenSize()
                    val nb = RectF(start)
                    val minS = dp(WHEEL_BOX_MIN_DP).toFloat()
                    when (grab) {
                        4 -> {
                            // 가운데가 화면 밖으로 나가지 않게
                            val cx = (start.centerX() + dx).coerceIn(0f, sw.toFloat())
                            val cy = (start.centerY() + dy).coerceIn(0f, sh.toFloat())
                            nb.offset(cx - start.centerX(), cy - start.centerY())
                        }
                        0 -> { nb.left = min(start.left + dx, start.right - minS); nb.top = min(start.top + dy, start.bottom - minS) }
                        1 -> { nb.right = max(start.right + dx, start.left + minS); nb.top = min(start.top + dy, start.bottom - minS) }
                        2 -> { nb.left = min(start.left + dx, start.right - minS); nb.bottom = max(start.bottom + dy, start.top + minS) }
                        else -> { nb.right = max(start.right + dx, start.left + minS); nb.bottom = max(start.bottom + dy, start.top + minS) }
                    }
                    saveWheelBox(nb)
                    syncWheel()      // 크기 · 세로/가로 · 들어가는 칸 수가 바뀌면 바로 다시 놓는다
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { grab = -1; true }
                else -> false
            }
        }
        try {
            wm?.addView(v, lp)
            wheel = v; wheelLp = lp
        } catch (e: Exception) {
            Bus.log("⚠️ 동그란 보스 사진을 띄우지 못했습니다: ${e.javaClass.simpleName}")
        }
    }

    /** 회전 스타일 창을 뗀다 */
    private fun removeWheel() {
        val v = wheel ?: return
        wheel = null; wheelLp = null
        try { wm?.removeView(v) } catch (_: Exception) {}
    }

    // ── v6.0 능력치 숫자 알림 (개발자용) ─────────────────────────────
    //
    //   • 능력치 구간 알림(MP3 · TTS)이 울릴 때 지금 읽은 숫자(아이콘 + 숫자)를 한 번 띄우고 부드럽게 사라진다.
    //   • 공증 터짐은 같은 자리에 빨간 "-250%".
    //   • 평소에는 창이 없다가 숫자가 올 때만 붙고, 다 사라지면 뗀다 (손가락은 언제나 통과).
    //   • [위치조절] 중에는 예시 숫자 · 점선 상자 · 모서리 점 4개 — 상자를 끌면 이동, 모서리 점으로 크기.
    //   • 처음 자리는 능력치 줄(방깍·공증·공속·마법회복 아이콘) 바로 위. 옮기면 세로/가로 화면마다 따로 기억한다.
    private var statPop: StatPopView? = null
    private var statPopLp: WindowManager.LayoutParams? = null
    private var statPopFading = false

    private fun statPopWanted(): Boolean = Prefs.statEnabled(this) && Prefs.statPopOn(this)

    /** 상자 (화면 px) */
    private fun statPopBox(): RectF {
        val (sw, sh) = screenSize()
        Prefs.statPopBox(this, sw > sh)?.let { b -> return RectF(b[0] * sw, b[1] * sh, b[2] * sw, b[3] * sh) }
        val h = dp(STATPOP_DEF_H_DP).toFloat()
        val row = Bus.statRow
        val cx: Float; val bottom: Float; val rowW: Float
        if (row != null) {
            cx = (row[0] + row[2]) / 2f * sw; bottom = row[1] * sh - dp(6); rowW = (row[2] - row[0]) * sw
        } else {
            // 아직 능력치 줄을 못 찾음 → 게임 화면 기준 대략 그 자리 (가로 69% · 세로 72.5% 위)
            val a = Bus.gameArea
            val gx0 = if (sw > sh && a != null) a[0] * sw else 0f
            val gx1 = if (sw > sh && a != null) a[1] * sw else sw.toFloat()
            cx = gx0 + (gx1 - gx0) * 0.69f; bottom = sh * 0.725f; rowW = (gx1 - gx0) * 0.25f
        }
        val w = max(dp(STATPOP_DEF_W_DP).toFloat(), rowW)
        val l = (cx - w / 2f).coerceIn(0f, max(0f, sw - w))
        val t = (bottom - h).coerceIn(0f, max(0f, sh - h))
        return RectF(l, t, l + w, t + h)
    }

    private fun saveStatPopBox(b: RectF) {
        val (sw, sh) = screenSize()
        Prefs.setStatPopBox(this, floatArrayOf(b.left / sw, b.top / sh, b.right / sw, b.bottom / sh), sw > sh)
    }

    /** 창 둘레 여백 — 모서리 점 · 튀어나오고 떠오르는 움직임이 잘리지 않게 */
    private fun statPopMargin(b: RectF): Float = dp(16) + b.height() * 0.3f

    private fun statPopFlags(): Int = if (editing) editFlags else normalFlags

    private fun statPopWinAlpha(): Float = if (editing || useA11yWin) 1f else 0.8f

    private fun applyStatPopTouchMode() {
        val lp = statPopLp ?: return
        val f = statPopFlags(); val a = statPopWinAlpha()
        if (lp.flags == f && lp.alpha == a) return
        lp.flags = f; lp.alpha = a
        try { wm?.updateViewLayout(statPop, lp) } catch (_: Exception) {}
    }

    private fun layoutStatPop() {
        val v = statPop ?: return
        val lp = statPopLp ?: return
        val b = statPopBox()
        val m = statPopMargin(b)
        v.margin = m
        val w = (b.width() + 2f * m).roundToInt(); val h = (b.height() + 2f * m).roundToInt()
        val x = (b.left - m).roundToInt(); val y = (b.top - m).roundToInt()
        if (lp.width == w && lp.height == h && lp.x == x && lp.y == y) return
        lp.width = w; lp.height = h; lp.x = x; lp.y = y
        try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {}
    }

    /** 능력치 숫자를 띄운다 (CaptureService → Bus.statPop) */
    private fun showStatPop(key: String, text: String, kind: Int) {
        if (!statPopWanted() || Prefs.voiceOnly(this) || Bus.lobby) return
        if (editing) return            // 위치조절 중에는 예시만
        cancelStatPopFade()
        if (statPop == null) buildStatPop()
        val v = statPop ?: return
        layoutStatPop()
        v.push(StatPopView.Pop(key, text, kind))
    }

    private fun syncStatPop() {
        if (editing && statPopWanted()) {
            cancelStatPopFade()
            var created = false
            if (statPop == null) { buildStatPop(); created = true }
            val v = statPop ?: return
            v.clear()
            v.editing = true
            layoutStatPop()
            applyStatPopTouchMode()
            if (created) restack()
            return
        }
        val v = statPop ?: return
        if (statPopFading) return       // 예시가 흐려지는 중
        if (v.editing) {
            // [위치조절] 을 끝냄 → 예시 숫자가 부드럽게 흐려지며 사라진다
            v.editing = false
            applyStatPopTouchMode()
            if (!statPopWanted() || !v.busy) {
                statPopFading = true
                v.editing = true            // 흐려지는 동안 예시를 그대로 보여 준다 (터치는 이미 통과)
                v.animate().cancel()
                v.animate().alpha(0f).setDuration(STATPOP_PREVIEW_FADE_MS).withEndAction {
                    if (statPopFading) removeStatPop()
                }.start()
            }
            return
        }
        if (!statPopWanted() && !v.busy) { removeStatPop(); return }
        layoutStatPop()                 // 화면을 돌렸을 때 등
    }

    private fun cancelStatPopFade() {
        if (!statPopFading) return
        statPopFading = false
        statPop?.let { it.animate().cancel(); it.alpha = 1f; it.editing = false }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildStatPop() {
        val v = StatPopView(uiCtx)
        val b0 = statPopBox()
        val m0 = statPopMargin(b0)
        v.margin = m0
        v.editing = editing
        v.onIdle = { if (statPop === v && !editing && !statPopFading) removeStatPop() }
        val lp = WindowManager.LayoutParams((b0.width() + 2f * m0).roundToInt(), (b0.height() + 2f * m0).roundToInt(),
            overlayType(), statPopFlags(), PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (b0.left - m0).roundToInt(); y = (b0.top - m0).roundToInt()
            alpha = statPopWinAlpha()
        }
        // 위치조절 중에만: 상자 안을 끌면 이동, 네 모서리 점을 끌면 그 반대쪽 모서리를 붙잡고 크기가 바뀐다
        var grab = -1            // 0~3 모서리 · 4 이동
        var sx = 0f; var sy = 0f
        var start = RectF()
        v.setOnTouchListener { _, ev ->
            if (!editing) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val c = v.hitCorner(ev.x, ev.y)
                    grab = if (c >= 0) c else 4
                    sx = ev.rawX; sy = ev.rawY
                    start = statPopBox()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (grab < 0) return@setOnTouchListener true
                    val dx = ev.rawX - sx; val dy = ev.rawY - sy
                    val (sw, sh) = screenSize()
                    val nb = RectF(start)
                    val minS = dp(STATPOP_MIN_DP).toFloat()
                    when (grab) {
                        4 -> {
                            val cx = (start.centerX() + dx).coerceIn(0f, sw.toFloat())
                            val cy = (start.centerY() + dy).coerceIn(0f, sh.toFloat())
                            nb.offset(cx - start.centerX(), cy - start.centerY())
                        }
                        0 -> { nb.left = min(start.left + dx, start.right - minS); nb.top = min(start.top + dy, start.bottom - minS) }
                        1 -> { nb.right = max(start.right + dx, start.left + minS); nb.top = min(start.top + dy, start.bottom - minS) }
                        2 -> { nb.left = min(start.left + dx, start.right - minS); nb.bottom = max(start.bottom + dy, start.top + minS) }
                        else -> { nb.right = max(start.right + dx, start.left + minS); nb.bottom = max(start.bottom + dy, start.top + minS) }
                    }
                    saveStatPopBox(nb)
                    layoutStatPop()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { grab = -1; true }
                else -> false
            }
        }
        try {
            wm?.addView(v, lp)
            statPop = v; statPopLp = lp
        } catch (e: Exception) {
            Bus.log("⚠️ 능력치 숫자를 띄우지 못했습니다: ${e.javaClass.simpleName}")
        }
    }

    /** 능력치 숫자 창을 뗀다 */
    private fun removeStatPop() {
        val v = statPop ?: return
        statPop = null; statPopLp = null; statPopFading = false
        v.onIdle = null
        v.animate().cancel()
        try { wm?.removeView(v) } catch (_: Exception) {}
    }

    private fun removeStat() {
        main.removeCallbacks(statTick); stTickPosted = false
        statView?.let { it.animate().cancel(); try { wm?.removeView(it) } catch (_: Exception) {} }
        statView = null; statLp = null; statFadeRunning = false; statShownEditing = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** 태블릿을 돌리면 화면 밖으로 나간 사진 줄·버튼을 안으로 들여온다 */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (zoneView != null) finishZoneEdit(fast = true, save = false)   // 방향이 바뀌면 인식위치 조절을 닫는다 (방향마다 따로 저장)
        val (sw, sh) = screenSize()
        stripLp?.let { lp ->
            lp.x = lp.x.coerceIn(0, max(0, sw - dp(60))); lp.y = lp.y.coerceIn(0, max(0, sh - dp(60)))
        }
        chipLp?.let { lp ->
            lp.x = lp.x.coerceIn(0, max(0, sw - dp(80))); lp.y = lp.y.coerceIn(0, max(0, sh - dp(40)))
            chip?.let { v -> try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {} }
        }
        remainLp?.let { lp ->
            lp.width = min(lp.width, sw); lp.height = min(lp.height, sh)
            lp.x = lp.x.coerceIn(0, max(0, sw - lp.width)); lp.y = lp.y.coerceIn(0, max(0, sh - lp.height))
            rmX = lp.x.toFloat(); rmY = lp.y.toFloat(); rmW = lp.width.toFloat(); rmH = lp.height.toFloat()
            rmTx = rmX; rmTy = rmY; rmTw = rmW; rmTh = rmH
            remain?.let { v -> try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {} }
        }
        statLp?.let { lp ->
            lp.width = min(lp.width, sw); lp.height = min(lp.height, sh)
            lp.x = lp.x.coerceIn(0, max(0, sw - lp.width)); lp.y = lp.y.coerceIn(0, max(0, sh - lp.height))
            stX = lp.x.toFloat(); stY = lp.y.toFloat(); stW = lp.width.toFloat(); stH = lp.height.toFloat()
            stTx = stX; stTy = stY; stTw = stW; stTh = stH
            statView?.let { v -> try { wm?.updateViewLayout(v, lp) } catch (_: Exception) {} }
        }
        render()
    }

    /** 보스볼륨 샘플 — 막대에서 손을 떼면 지금 크기로 짧게 읽어 준다 (처음 쓸 때 음성 엔진을 만든다) */
    private var sampleSpeaker: Speaker? = null

    private fun sampleVoice() {
        try {
            val sp = sampleSpeaker ?: Speaker(this).also { sampleSpeaker = it }
            sp.say("보스 알림 음량입니다")
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        chipPulse?.cancel(); chipPulse = null
        try { sampleSpeaker?.release() } catch (_: Exception) {}
        sampleSpeaker = null
        main.removeCallbacks(fadeRunnable)
        main.removeCallbacks(clearFlash)
        main.removeCallbacks(resizeTick)
        main.removeCallbacks(remainTick)
        main.removeCallbacks(statTick)
        hideLoading(fast = true)
        hideNotice()
        Bus.onCropOpened = null
        Bus.onNotice = null
        Bus.onGameDisplay = null
        Bus.onStatPop = null
        Bus.removeChangeListener(listener)
        if (zoneView != null) finishZoneEdit(fast = true, save = true)
        Bus.zoneEditing = false
        hidePanel(fast = true)
        hideEditBar(fast = true)
        removeWheel()
        removeStatPop()
        try { if (remain != null) wm?.removeView(remain) } catch (_: Exception) {}
        try { if (statView != null) wm?.removeView(statView) } catch (_: Exception) {}
        statView = null
        try { if (strip != null) wm?.removeView(strip) } catch (_: Exception) {}
        try { if (chip != null) wm?.removeView(chip) } catch (_: Exception) {}
        strip = null; chip = null
        super.onDestroy()
    }

    companion object {
        /** v5.6: 팝업·설정창이 사라지는 시간 (부드럽게 흐려짐) / 나타나는 시간 */
        private const val POPUP_FADE_MS = 260L
        private const val POPUP_FADE_IN_MS = 160L
        /** v5.8: [보스설정] 아래 '2배' 글자색 */
        private val SPEED_GREEN = Color.parseColor("#FF2ECC71")
        /** v5.9: 회전 스타일 가운데 큰 원 테두리 색 — 태초 초록 · 침공 주황 */
        private val WHEEL_NORMAL_COLOR = Color.parseColor("#FF2ECC71")
        private val WHEEL_INV_COLOR = Color.parseColor("#FFF57C1F")
        /** v6.0: 회전 · 겹침 스타일 상자의 가장 작은 한 변 (dp) */
        private const val WHEEL_BOX_MIN_DP = 48
        /** v6.0 능력치 숫자 상자 — 처음 크기 · 가장 작은 크기 (dp) */
        private const val STATPOP_DEF_W_DP = 150
        private const val STATPOP_DEF_H_DP = 58
        private const val STATPOP_MIN_DP = 36
        /** 위치조절을 끝냈을 때 예시 숫자가 흐려지며 사라지는 시간 */
        private const val STATPOP_PREVIEW_FADE_MS = 900L
        /** v5.9: 경보 타이머 소식 사이를 이어 그리는 최대 시간 */
        private const val WARN_EXTRAP_MS = 1500L

        /** 이 시간 동안 안 쓰면 [보스설정] 버튼을 흐리게 한다 */
        private const val IDLE_FADE_MS = 60_000L
        private const val IDLE_ALPHA = 0.3f

        /** 크기를 조절할 때 손가락 움직임 중 반영하는 비율 (1.0 보다 작을수록 천천히) */
        private const val RESIZE_DAMPING = 0.8f

        /** 화면에 그리는 크기가 목표 크기로 다가가는 비율(프레임당) — 작을수록 부드럽지만 느리다 */
        private const val RESIZE_EASE = 0.30f

        /** 위치조절 완료 후 예시 사진이 사라지는 데 걸리는 시간 */
        private const val PREVIEW_FADE_MS = 2000L

        /** 설정 창 가장 작은 크기 (dp, v5.4) */
        private const val PANEL_MIN_W = 200
        private const val PANEL_MIN_H = 140

        /** 공증 터짐 때 능력치 창의 공증 숫자를 빨갛게 보이는 시간 (v5.3) */
        private const val STAT_CRASH_RED_MS = 2500L

        /** 인식위치 완료 후 박스가 천천히 사라지는 데 걸리는 시간 — 다 사라지면 인식을 다시 시작한다 (v3.6) */
        private const val ZONE_FADE_MS = 2200L

        /** 조절 화면에서 크기를 맞춰볼 때 쓰는 예시 (판 끝까지 간 경우 11장) */
        private val PREVIEW = listOf(
            "그런트", "윔", "거대 전기로봇", "닥터", "샤먼", "악마 모노폴리",
            "매지션", "콜디스트", "사신", "쿨타임", "쌍둥이 슬라임"
        )

        /** 태초 조절 화면 예시 (태초 한 판 8마리 — 30·60·80R 은 태초 전용 보스) (v4.9) */
        private val PREVIEW_NORMAL = listOf(
            "그런트", "윔", "나하투", "콜디스트", "샤먼", "반파이어", "매지션", "블랑카"
        )

        fun canDraw(ctx: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)

        fun start(ctx: Context) {
            if (!Prefs.overlayEnabled(ctx) || !canDraw(ctx)) return
            try { ctx.startService(Intent(ctx, OverlayService::class.java)) } catch (_: Exception) {}
        }

        fun stop(ctx: Context) {
            try { ctx.stopService(Intent(ctx, OverlayService::class.java)) } catch (_: Exception) {}
        }
    }
}

/**
 * 동그란 보스 사진을 한 줄로 그리는 뷰. 배경은 완전히 투명하다.
 * 라운드 글자 없이 보스 사진만, 사진끼리 거의 붙여서 그린다.
 *
 * 조절 모드에서는 테두리에 주황 점 8개(네 모서리 + 네 변 가운데)가 생긴다.
 *   • 어느 점을 끌든 줄바꿈 없이 전체 크기만 바뀐다 (한 줄 사진 수는 그대로)
 *   • 변 가운데 점 → 그 변을 따라 크기 변경, 모서리 점 → 비율을 지키며 키움·줄임
 */
class BossStripView(ctx: Context) : View(ctx) {

    data class Item(val boss: String, val special: Boolean)

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private var items: List<Item> = emptyList()
    private var vertical = true
    private var maxD = dp(56f).toInt()
    private var lengthPx = dp(600f).toInt()
    private var shrink = true
    private var editing = false
    private var highlightLast = false
    private var reverseLines = false

    /** 지금 그리는 사진 지름(px) */
    var d = maxD
        private set
    /** 사진 사이 간격 — 최대한 붙인다 */
    private val gap get() = dp(1f).toInt()
    /** 조절 중에는 주황 테두리·점 자리를 넉넉히, 평소에는 게임을 덜 가리게 좁게 */
    private val pad get() = dp(if (editing) 14f else 2f).toInt()

    private val circles = BossCircles(ctx)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val editPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#F39C12"); strokeWidth = dp(2.5f)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F39C12") }
    private val handleRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = dp(1.5f)
    }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = dp(13f); typeface = Typeface.DEFAULT_BOLD
    }

    fun update(items: List<Item>, vertical: Boolean, maxD: Int, lengthPx: Int,
               shrink: Boolean, editing: Boolean, highlightLast: Boolean, reverseLines: Boolean = false) {
        this.items = items; this.vertical = vertical; this.maxD = maxD
        this.lengthPx = lengthPx; this.shrink = shrink; this.editing = editing
        this.highlightLast = highlightLast; this.reverseLines = reverseLines
        d = computeD()
        requestLayout(); invalidate()
    }

    /**
     * 한 줄에 놓을 사진 수 — 이제는 늘 전부(한 줄). 줄바꿈 없이, 고른 배치(가로/세로) 방향으로만 늘어선다.
     * 자동 축소가 켜져 있으면 줄 길이에 맞춰 사진을 줄이고, 꺼져 있으면 설정한 크기 그대로 둔다.
     */
    private fun perLine(): Int = max(1, items.size)   // v3.0 — 늘 한 줄(가로면 가로 한 줄, 세로면 세로 한 줄)

    private fun lineCount(): Int {
        val n = max(1, items.size); val per = perLine()
        return (n + per - 1) / per
    }

    /** 둘째 줄부터 늘어난 폭(px) — 화면 가장자리 쪽이면 창을 이만큼 안쪽으로 옮긴다 */
    fun extraAcross(): Int = if (items.isEmpty()) 0 else (lineCount() - 1) * (d + gap)

    fun itemCount(): Int = items.size

    /** 지금 한 줄에 놓인 사진 수 (크기를 조절할 때 이 수를 그대로 지켜 줄바꿈을 막는다) */
    fun linesPerRow(): Int = perLine()

    fun padPx(): Int = pad
    fun gapPx(): Int = gap

    /** 사진 지름 dd, 한 줄에 per 장일 때 이 뷰의 크기 (너비 to 높이) */
    fun sizeFor(dd: Int, per: Int): Pair<Int, Int> {
        val n = max(1, items.size)
        val p = per.coerceIn(1, n)
        val lines = (n + p - 1) / p
        val len = p * dd + (p - 1) * gap
        val across = lines * dd + (lines - 1) * gap
        return if (vertical) (across + pad * 2) to (len + pad * 2)
        else (len + pad * 2) to (across + pad * 2)
    }

    /** 보스 수와 길이에 맞춰 사진 지름을 정한다 */
    private fun computeD(): Int {
        val n = max(1, items.size)
        if (!shrink) return maxD
        val per = (lengthPx - (n - 1) * gap) / n
        return per.coerceIn(dp(16f).toInt(), maxD)
    }

    /** n 장을 지름 dd 로 늘어놓을 때 필요한 줄 길이(px) */
    fun lengthFor(dd: Int, n: Int = items.size): Int = max(1, n) * dd + (max(1, n) - 1) * gap

    /** 사진 줄의 실제 길이(px) — 길이 조절의 시작점 */
    fun currentLengthPx(): Int = if (vertical) height - pad * 2 else width - pad * 2

    // ── 조절 점 ──
    companion object {
        const val H_LEFT = 1
        const val H_RIGHT = 2
        const val H_TOP = 4
        const val H_BOTTOM = 8
    }

    private fun handlePoints(): List<Pair<Int, Pair<Float, Float>>> {
        val l = pad / 2f; val t = pad / 2f
        val r = width - pad / 2f; val b = height - pad / 2f
        val cx = width / 2f; val cy = height / 2f
        return listOf(
            (H_LEFT or H_TOP) to (l to t), H_TOP to (cx to t), (H_RIGHT or H_TOP) to (r to t),
            H_LEFT to (l to cy), H_RIGHT to (r to cy),
            (H_LEFT or H_BOTTOM) to (l to b), H_BOTTOM to (cx to b), (H_RIGHT or H_BOTTOM) to (r to b)
        )
    }

    /** 누른 곳이 어느 조절 점인지 (없으면 0) — 손가락·마우스로 잡기 쉽게 넉넉히 본다 */
    fun hitHandle(x: Float, y: Float): Int {
        if (!editing) return 0
        val r = dp(24f)
        var best = 0; var bestDist = Float.MAX_VALUE
        for ((code, p) in handlePoints()) {
            val dx = x - p.first; val dy = y - p.second
            val dist = dx * dx + dy * dy
            if (kotlin.math.abs(dx) < r && kotlin.math.abs(dy) < r && dist < bestDist) {
                best = code; bestDist = dist
            }
        }
        return best
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val n = items.size
        if (n == 0) {
            if (editing) setMeasuredDimension(dp(160f).toInt(), dp(48f).toInt())
            else setMeasuredDimension(1, 1)
            return
        }
        val len = lengthFor(d, perLine())
        val lines = lineCount()
        val across = lines * d + (lines - 1) * gap
        if (vertical) setMeasuredDimension(across + pad * 2, len + pad * 2)
        else setMeasuredDimension(len + pad * 2, across + pad * 2)
    }

    override fun onDraw(canvas: Canvas) {
        if (items.isEmpty()) {
            if (editing) {
                canvas.drawRoundRect(RectF(2f, 2f, width - 2f, height - 2f), dp(10f), dp(10f), editPaint)
                canvas.drawText("보스 대기 중", dp(14f), height / 2f + dp(5f), emptyPaint)
            }
            return
        }
        val per = perLine()
        val lines = lineCount()
        for ((i, it) in items.withIndex()) {
            // 줄 번호 — 화면 가장자리 쪽이면 첫 줄이 바깥(오른쪽·아래)에, 다음 줄이 안쪽으로 쌓인다
            val line = if (reverseLines) lines - 1 - i / per else i / per
            val off = (i % per) * (d + gap) + d / 2f
            val acr = line * (d + gap) + d / 2f
            val cx = if (vertical) pad + acr else pad + off
            val cy = if (vertical) pad + off else pad + acr
            circles.get(it.boss, d)?.let { bmp ->
                canvas.drawBitmap(bmp, null, RectF(cx - d / 2f, cy - d / 2f, cx + d / 2f, cy + d / 2f), bmpPaint)
            }
            ringPaint.color = if (it.special) Color.parseColor("#E74C3C") else Color.WHITE
            ringPaint.strokeWidth = if (it.special) max(dp(2f), d * 0.06f) else max(dp(1.2f), d * 0.03f)
            canvas.drawCircle(cx, cy, d / 2f - ringPaint.strokeWidth / 2f, ringPaint)

            if (highlightLast && i == items.size - 1) {
                // 방금 인식된 보스 — 사진 테두리 위에 겹쳐 그린다 (바깥에 그리면 좁은 여백에서 잘린다)
                ringPaint.color = Color.parseColor("#F39C12")
                ringPaint.strokeWidth = max(dp(2.5f), d * 0.07f)
                canvas.drawCircle(cx, cy, d / 2f - ringPaint.strokeWidth / 2f, ringPaint)
            }
        }

        if (editing) {
            canvas.drawRoundRect(RectF(pad / 2f, pad / 2f, width - pad / 2f, height - pad / 2f),
                dp(10f), dp(10f), editPaint)
            for ((_, p) in handlePoints()) {
                canvas.drawCircle(p.first, p.second, dp(8f), handlePaint)
                canvas.drawCircle(p.first, p.second, dp(8f), handleRim)
            }
        }
    }
}

/**
 * 남은 보스(80R 예상) 사진을 보여 주는 창의 뷰. 배경은 완전히 투명하다.
 *
 * 사진은 창 크기에 맞춰 알아서 배치된다 — 창을 가로로 길게 하면 한 줄(4×1),
 * 네모에 가깝게 하면 2×2, 세로로 길게 하면 세로 한 줄(1×4). 사진 크기도 창에 꽉 차게 맞춘다.
 * 배치가 바뀔 때 사진이 제자리에서 새 자리로 미끄러지듯 움직인다.
 *
 * 퍼센트·글자 없이 사진만 보여 준다. [위치조절] 중에는 파란 테두리와 점 8개가 생긴다.
 */
class RemainView(ctx: Context) : View(ctx) {

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val circles = BossCircles(ctx)
    private var items: List<String> = emptyList()
    private var editing = false

    /** 조절 중 위쪽에 보이는 이름표 글자 (v4.9) */
    var label: String = "80R예상보스"

    /** 지금 쓰는 칸 수 (경계에서 배치가 깜빡이지 않게 기억해 둔다) */
    private var cols = 0

    private val pad get() = dp(10f)
    private val gap get() = dp(3f)

    /** 사진 한 장의 지금 그리는 자리 (목표 자리로 조금씩 다가간다) */
    private class Cell(var x: Float, var y: Float, var d: Float)
    private var cells: List<Cell> = emptyList()
    private var snapNext = true

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE
    }
    private val editColor = Color.parseColor("#3498DB")
    private val editPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = editColor; strokeWidth = dp(2.5f)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = editColor }
    private val handleRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = dp(1.5f)
    }
    // 이름표 — [인식위치] 박스처럼 위쪽 선 가운데에 붙는다 (선이 이름표 뒤로 지나간다)
    private val pillFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#F0101A24") }
    private val pillLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1.5f); color = editColor }
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = dp(12f); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }

    /** 조절 중 테두리의 위쪽 선 (이름표가 잘리지 않게 조금 내려 그린다) */
    private val editTop get() = dp(12f)

    fun update(items: List<String>, editing: Boolean) {
        if (items.size != this.items.size) snapNext = true   // 장수가 달라지면 새로 배치
        this.items = items; this.editing = editing
        invalidate()
    }

    /** 창 크기에 가장 크게 들어가는 칸 수를 골라, 사진마다 (x, y, 지름) 목표를 돌려준다 */
    private fun computeTargets(): List<FloatArray> {
        val n = items.size
        if (n == 0 || width <= 0 || height <= 0) return emptyList()
        // 조절 중에는 위쪽 이름표 자리만큼 사진을 아래로 내린다
        val top = if (editing) editTop + dp(13f) else pad
        val iw = width - pad * 2; val ih = height - pad - top
        fun dFor(c: Int): Float {
            val rows = (n + c - 1) / c
            return min((iw - (c - 1) * gap) / c, (ih - (rows - 1) * gap) / rows)
        }
        var best = 1; var bestD = dFor(1)
        for (c in 2..n) {
            val dd = dFor(c)
            if (dd > bestD + 0.5f) { best = c; bestD = dd }
        }
        // 경계에서 칸 수가 왔다갔다 하지 않게 — 지금 칸 수가 거의 비슷하게 크면 그대로 둔다
        if (cols in 1..n) {
            val cd = dFor(cols)
            if (cd >= bestD * 0.96f) { best = cols; bestD = cd }
        }
        cols = best
        val d = max(dp(12f), bestD)
        val rows = (n + cols - 1) / cols
        val gridH = rows * d + (rows - 1) * gap
        val out = ArrayList<FloatArray>(n)
        for (i in 0 until n) {
            val r = i / cols; val c = i % cols
            val inRow = if (r == rows - 1) n - r * cols else cols   // 마지막 줄은 가운데 정렬
            val rowW = inRow * d + (inRow - 1) * gap
            out.add(floatArrayOf(
                pad + (iw - rowW) / 2f + c * (d + gap),
                top + (ih - gridH) / 2f + r * (d + gap),
                d
            ))
        }
        return out
    }

    // ── 조절 점 (BossStripView 와 같은 8개) ──
    private fun handlePoints(): List<Pair<Int, Pair<Float, Float>>> {
        val l = pad / 2f; val t = editTop
        val r = width - pad / 2f; val b = height - pad / 2f
        val cx = width / 2f; val cy = (t + b) / 2f
        val L = BossStripView.H_LEFT; val R = BossStripView.H_RIGHT
        val T = BossStripView.H_TOP; val B = BossStripView.H_BOTTOM
        return listOf(
            (L or T) to (l to t), T to (cx to t), (R or T) to (r to t),
            L to (l to cy), R to (r to cy),
            (L or B) to (l to b), B to (cx to b), (R or B) to (r to b)
        )
    }

    /** 누른 곳이 어느 조절 점인지 (없으면 0) */
    fun hitHandle(x: Float, y: Float): Int {
        if (!editing) return 0
        val r = dp(24f)
        var best = 0; var bestDist = Float.MAX_VALUE
        for ((code, p) in handlePoints()) {
            val dx = x - p.first; val dy = y - p.second
            val dist = dx * dx + dy * dy
            if (kotlin.math.abs(dx) < r && kotlin.math.abs(dy) < r && dist < bestDist) {
                best = code; bestDist = dist
            }
        }
        return best
    }

    override fun onDraw(canvas: Canvas) {
        val t = computeTargets()
        var moving = false
        if (t.isNotEmpty()) {
            if (snapNext || cells.size != t.size) {
                cells = t.map { Cell(it[0], it[1], it[2]) }
                snapNext = false
            }
            for ((i, tg) in t.withIndex()) {
                val c = cells[i]
                c.x = ease(c.x, tg[0]); c.y = ease(c.y, tg[1]); c.d = ease(c.d, tg[2])
                if (c.x != tg[0] || c.y != tg[1] || c.d != tg[2]) moving = true
            }
            for ((i, boss) in items.withIndex()) {
                val c = cells[i]
                circles.get(boss, c.d.roundToInt())?.let { bmp ->
                    canvas.drawBitmap(bmp, null, RectF(c.x, c.y, c.x + c.d, c.y + c.d), bmpPaint)
                }
                ringPaint.strokeWidth = max(dp(1.2f), c.d * 0.03f)
                canvas.drawCircle(c.x + c.d / 2f, c.y + c.d / 2f, c.d / 2f - ringPaint.strokeWidth / 2f, ringPaint)
            }
        }
        if (editing) {
            canvas.drawRoundRect(RectF(pad / 2f, editTop, width - pad / 2f, height - pad / 2f),
                dp(10f), dp(10f), editPaint)
            for ((_, p) in handlePoints()) {
                canvas.drawCircle(p.first, p.second, dp(8f), handlePaint)
                canvas.drawCircle(p.first, p.second, dp(8f), handleRim)
            }
            // 이름표 "80R예상보스"(침공) / "80R확정보스"(태초) — 위쪽 선 가운데 (v4.9)
            val label = this.label
            val tw = pillText.measureText(label)
            val ph = dp(22f)
            val cy = editTop
            val pill = RectF(width / 2f - tw / 2f - dp(9f), cy - ph / 2f, width / 2f + tw / 2f + dp(9f), cy + ph / 2f)
            canvas.drawRoundRect(pill, ph / 2f, ph / 2f, pillFill)
            canvas.drawRoundRect(pill, ph / 2f, ph / 2f, pillLine)
            val fm = pillText.fontMetrics
            canvas.drawText(label, pill.centerX(), pill.centerY() - (fm.ascent + fm.descent) / 2f, pillText)
        }
        if (moving) postInvalidateOnAnimation()
    }

    /** 현재 값 c 를 목표 값 t 쪽으로 조금 옮긴다 (거의 도착하면 딱 맞춘다) */
    private fun ease(c: Float, t: Float): Float {
        val n = c + (t - c) * 0.30f
        return if (kotlin.math.abs(t - n) < 0.4f) t else n
    }
}
