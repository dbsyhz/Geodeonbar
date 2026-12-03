package com.limbus.giftoverlay.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.limbus.giftoverlay.R
import com.limbus.giftoverlay.util.ScreenLayoutCalculator
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 림버스 컴퍼니 황동 명판 스타일의 초슬림 접이식 모바일 오버레이 스탑워치.
 * - 평소에는 시계 아이콘 + 경과 시간만 컴팩트하게 표시해 게임 UI 방해를 최소화합니다.
 * - 탭하면 시작/일시정지, 리셋 버튼이 펼쳐지고 4초 뒤 자동으로 접힙니다.
 * - 드래그로 화면 어디든 이동 가능하며 위치가 저장됩니다(기본: 우측 상단 여백).
 * - OCR에서 1층 진입이 감지되면 0초 대기 상태에서 자동으로 타이머를 시작합니다.
 */
class StopwatchOverlayManager(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "geodeonbar_prefs"
        private const val KEY_X_RATIO = "stopwatch_x_ratio_v2"
        private const val KEY_Y_RATIO = "stopwatch_y_ratio_v2"
        private const val DEFAULT_X_RATIO = 0.88f
        private const val DEFAULT_Y_RATIO = 0.13f
        private const val TICK_INTERVAL_MS = 100L
        private const val AUTO_COLLAPSE_MS = 4000L
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var rootView: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var clockIconView: ImageView? = null
    private var totalTimeView: TextView? = null
    private var controlsContainer: LinearLayout? = null
    private var btnPlayPause: ImageView? = null

    private var enabled: Boolean = false
    private var currentAlpha: Float = 1.0f
    private var currentSizeProgress: Int = 30

    private var isRunning: Boolean = false
    private var accumulatedTotalMs: Long = 0L
    private var runStartRealtimeMs: Long = 0L

    private var isExpanded: Boolean = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isRunning || rootView == null) return
            updateTimeText()
            mainHandler.postDelayed(this, TICK_INTERVAL_MS)
        }
    }

    private val autoCollapseRunnable = Runnable {
        setExpanded(false)
    }

    fun isVisible(): Boolean = rootView != null

    fun setEnabled(isEnabled: Boolean) {
        enabled = isEnabled
        if (enabled) {
            show()
        } else {
            hide()
        }
    }

    fun setAlpha(alpha: Float) {
        currentAlpha = alpha.coerceIn(0.30f, 1.0f)
        rootView?.alpha = currentAlpha
    }

    fun setSizeProgress(progress: Int) {
        val clamped = progress.coerceIn(0, 100)
        if (clamped == currentSizeProgress && rootView != null) return
        currentSizeProgress = clamped
        if (rootView != null) {
            rebuildOverlayView()
        }
    }

    fun show() {
        if (!enabled) return
        if (rootView != null) {
            updateVisualState()
            return
        }
        createOverlayWindow()
        updateVisualState()
        if (isRunning) {
            scheduleTick()
        }
    }

    fun hide() {
        mainHandler.removeCallbacks(tickRunnable)
        mainHandler.removeCallbacks(autoCollapseRunnable)
        rootView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        rootView = null
        layoutParams = null
        clockIconView = null
        totalTimeView = null
        controlsContainer = null
        btnPlayPause = null
        isExpanded = false
    }

    fun refreshLayoutForOrientationChange() {
        val view = rootView ?: return
        val params = layoutParams ?: return
        val metrics = ScreenLayoutCalculator.getSafeMetrics(context)
        val xRatio = prefs.getFloat(KEY_X_RATIO, DEFAULT_X_RATIO).coerceIn(0.05f, 0.95f)
        val yRatio = prefs.getFloat(KEY_Y_RATIO, DEFAULT_Y_RATIO).coerceIn(0.0f, 0.92f)
        val viewW = view.width.takeIf { it > 0 } ?: (metrics.density * 92f).roundToInt()
        val viewH = view.height.takeIf { it > 0 } ?: (metrics.density * 30f).roundToInt()
        params.x = ((metrics.widthPx * xRatio).roundToInt() - viewW / 2)
            .coerceIn(metrics.safeLeft, (metrics.widthPx - metrics.safeRight - viewW).coerceAtLeast(metrics.safeLeft))
        params.y = (metrics.heightPx * yRatio).roundToInt()
            .coerceIn(metrics.safeTop, (metrics.heightPx - metrics.safeBottom - viewH).coerceAtLeast(metrics.safeTop))
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    /**
     * OCR에서 1층 진입이 감지됐을 때 아직 시작 전(0초)이면 자동으로 타이머를 시작합니다.
     */
    fun onFloorDetected(floor: Int) {
        if (!enabled || floor != 1) return
        if (!isRunning && getTotalElapsedMs() == 0L) {
            startTimer()
        }
    }

    fun startTimer() {
        if (isRunning) return
        runStartRealtimeMs = SystemClock.elapsedRealtime()
        isRunning = true
        updateVisualState()
        scheduleTick()
    }

    fun pauseTimer() {
        if (!isRunning) return
        val now = SystemClock.elapsedRealtime()
        accumulatedTotalMs += (now - runStartRealtimeMs).coerceAtLeast(0L)
        isRunning = false
        mainHandler.removeCallbacks(tickRunnable)
        updateVisualState()
    }

    fun toggleStartPause() {
        if (isRunning) pauseTimer() else startTimer()
    }

    fun reset() {
        mainHandler.removeCallbacks(tickRunnable)
        isRunning = false
        accumulatedTotalMs = 0L
        runStartRealtimeMs = 0L
        updateVisualState()
    }

    private fun scheduleTick() {
        mainHandler.removeCallbacks(tickRunnable)
        if (isRunning && rootView != null) {
            mainHandler.postDelayed(tickRunnable, TICK_INTERVAL_MS)
        }
    }

    private fun getTotalElapsedMs(): Long {
        return if (isRunning) {
            accumulatedTotalMs + (SystemClock.elapsedRealtime() - runStartRealtimeMs).coerceAtLeast(0L)
        } else {
            accumulatedTotalMs
        }
    }

    private fun formatTime(ms: Long): String {
        val safeMs = ms.coerceAtLeast(0L)
        val totalSeconds = safeMs / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        val tenths = (safeMs % 1000L) / 100L
        return if (hours > 0L) {
            String.format("%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format("%02d:%02d.%d", minutes, seconds, tenths)
        }
    }

    private fun currentSizeScale(): Float =
        ScreenLayoutCalculator.sizeProgressToScale(currentSizeProgress)

    private fun rebuildOverlayView() {
        val wasExpanded = isExpanded
        hide()
        if (enabled) {
            createOverlayWindow()
            isExpanded = wasExpanded
            updateVisualState()
            if (isRunning) scheduleTick()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createOverlayWindow() {
        val metrics = ScreenLayoutCalculator.getSafeMetrics(context)
        val d = metrics.density
        val scale = currentSizeScale().coerceIn(0.65f, 1.85f)
        fun dp(v: Float): Int = (v * d * scale).roundToInt().coerceAtLeast(1)

        val titleFont = runCatching { ResourcesCompat.getFont(context, R.font.limbus_title) }.getOrNull()
            ?: Typeface.DEFAULT_BOLD

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            alpha = currentAlpha
            setBackgroundResource(R.drawable.bg_limbus_overlay_bar)
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
        }

        val clockIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_dante_clock)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f)).apply {
                marginEnd = dp(5f)
            }
        }
        container.addView(clockIcon)

        val tvTotal = TextView(context).apply {
            text = "00:00.0"
            textSize = (12.0f * scale).coerceIn(8.5f, 22f)
            typeface = titleFont
            fontFeatureSettings = "tnum"
            setTextColor(Color.parseColor("#F7DFA8"))
            setShadowLayer(2.2f, 0f, 1.0f, Color.BLACK)
            maxLines = 1
        }
        container.addView(tvTotal)

        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6f)
            }
            visibility = View.GONE
        }

        val btnSize = dp(22f)
        val btnPad = dp(3.5f)
        val btnGap = dp(4f)

        fun makeControlButton(iconRes: Int, contentDesc: String, onClick: () -> Unit): ImageView {
            return ImageView(context).apply {
                setImageResource(iconRes)
                contentDescription = contentDesc
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundResource(R.drawable.bg_sw_btn)
                setPadding(btnPad, btnPad, btnPad, btnPad)
                layoutParams = LinearLayout.LayoutParams(btnSize, btnSize).apply {
                    marginEnd = btnGap
                }
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onClick()
                    scheduleAutoCollapse()
                }
            }
        }

        val playPauseBtn = makeControlButton(R.drawable.ic_sw_play, "시작 또는 일시정지") {
            toggleStartPause()
        }
        val resetBtn = makeControlButton(R.drawable.ic_sw_reset, "리셋") {
            reset()
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        }

        controls.addView(playPauseBtn)
        controls.addView(resetBtn)
        container.addView(controls)

        val typeFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val xRatio = prefs.getFloat(KEY_X_RATIO, DEFAULT_X_RATIO).coerceIn(0.05f, 0.95f)
        val yRatio = prefs.getFloat(KEY_Y_RATIO, DEFAULT_Y_RATIO).coerceIn(0.0f, 0.92f)
        val estW = (d * 92f * scale).roundToInt()
        val initX = ((metrics.widthPx * xRatio).roundToInt() - estW / 2)
            .coerceIn(metrics.safeLeft, (metrics.widthPx - metrics.safeRight - estW).coerceAtLeast(metrics.safeLeft))
        val initY = (metrics.heightPx * yRatio).roundToInt()
            .coerceIn(metrics.safeTop, (metrics.heightPx - metrics.safeBottom - dp(30f)).coerceAtLeast(metrics.safeTop))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            typeFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initX
            y = initY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val touchSlop = (8f * d).coerceAtLeast(10f)
        var downRawX = 0f
        var downRawY = 0f
        var startWinX = 0
        var startWinY = 0
        var dragging = false

        container.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startWinX = params.x
                    startWinY = params.y
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val m = ScreenLayoutCalculator.getSafeMetrics(context)
                        val maxX = (m.widthPx - m.safeRight - v.width).coerceAtLeast(m.safeLeft)
                        val maxY = (m.heightPx - m.safeBottom - v.height).coerceAtLeast(m.safeTop)
                        params.x = (startWinX + dx.roundToInt()).coerceIn(m.safeLeft, maxX)
                        params.y = (startWinY + dy.roundToInt()).coerceIn(m.safeTop, maxY)
                        runCatching { windowManager.updateViewLayout(container, params) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        val m = ScreenLayoutCalculator.getSafeMetrics(context)
                        val centerX = params.x + v.width / 2f
                        val newXRatio = (centerX / m.widthPx.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                        val newYRatio = (params.y.toFloat() / m.heightPx.coerceAtLeast(1)).coerceIn(0.0f, 0.92f)
                        prefs.edit()
                            .putFloat(KEY_X_RATIO, newXRatio)
                            .putFloat(KEY_Y_RATIO, newYRatio)
                            .apply()
                    } else {
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        setExpanded(!isExpanded)
                    }
                    true
                }

                else -> false
            }
        }

        runCatching { windowManager.addView(container, params) }
        rootView = container
        layoutParams = params
        clockIconView = clockIcon
        totalTimeView = tvTotal
        controlsContainer = controls
        btnPlayPause = playPauseBtn
    }

    private fun setExpanded(expand: Boolean) {
        isExpanded = expand
        controlsContainer?.visibility = if (expand) View.VISIBLE else View.GONE
        if (expand) {
            scheduleAutoCollapse()
        } else {
            mainHandler.removeCallbacks(autoCollapseRunnable)
        }
    }

    private fun scheduleAutoCollapse() {
        mainHandler.removeCallbacks(autoCollapseRunnable)
        mainHandler.postDelayed(autoCollapseRunnable, AUTO_COLLAPSE_MS)
    }

    private fun updateVisualState() {
        updateTimeText()
        btnPlayPause?.setImageResource(if (isRunning) R.drawable.ic_sw_pause else R.drawable.ic_sw_play)
        clockIconView?.alpha = if (isRunning) 1.0f else 0.55f
        totalTimeView?.setTextColor(
            Color.parseColor(if (isRunning) "#F7DFA8" else "#B8A890")
        )
        controlsContainer?.visibility = if (isExpanded) View.VISIBLE else View.GONE
    }

    private fun updateTimeText() {
        totalTimeView?.text = formatTime(getTotalElapsedMs())
    }
}
