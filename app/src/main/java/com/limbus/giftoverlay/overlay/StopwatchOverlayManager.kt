package com.limbus.giftoverlay.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.limbus.giftoverlay.R

/**
 * 거울던전 경과 시간을 화면 중앙 상단에 띄운다.
 *
 * 기프트 오버레이와 창을 따로 쓴다. 이유가 둘이다.
 * 1. 숨기기 버튼을 누를 수 있어야 하므로 FLAG_NOT_TOUCHABLE 을 걸 수 없다.
 *    (기프트 오버레이는 터치가 그대로 게임에 통과해야 한다)
 * 2. 전투·로딩처럼 기프트 오버레이를 숨기는 화면에서도 시계는 계속 보여야 한다.
 *
 * 그래서 서비스의 hideAll() 경로와 엮지 않는다. 사라지는 경우는 숨기기 버튼을
 * 눌렀을 때와 기능을 중지했을 때뿐이다.
 */
class StopwatchOverlayManager(private val context: Context) {

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var rootView: LinearLayout? = null
    private var timeText: TextView? = null

    /** SystemClock.elapsedRealtime 기준 시작 시각. 벽시계가 아니라 기기 가동 시간이라 시간대 변경에 흔들리지 않는다. */
    private var startedAtMs: Long = 0L

    /** 판이 끝나면 여기에 최종 경과 시간을 박아 두고 더 이상 세지 않는다. */
    private var frozenElapsedMs: Long? = null

    /** 이번 판에서 숨기기를 눌렀는지. 다음 판이 시작되면 풀린다. */
    private var dismissedThisRun = false

    /**
     * 판이 진행 중인지. 1층 팩 선택 화면은 머무는 동안 매 프레임 잡히므로
     * 이 플래그가 없으면 시계가 계속 0으로 되돌아간다.
     */
    private var runActive = false

    private var alpha: Float = 1.0f

    private val tick = object : Runnable {
        override fun run() {
            renderElapsed()
            if (frozenElapsedMs == null) {
                // 초가 바뀌는 순간에 맞춰 다음 갱신을 잡는다. 1000ms 고정이면 조금씩 밀린다.
                val sinceStart = SystemClock.elapsedRealtime() - startedAtMs
                handler.postDelayed(this, 1000L - (sinceStart % 1000L))
            }
        }
    }

    fun setAlpha(value: Float) {
        alpha = value.coerceIn(0.30f, 1.0f)
        rootView?.alpha = alpha
    }

    /** 1층 테마팩 선택이 잡히면 호출. 0부터 다시 세고, 지난 판에 눌렀던 숨기기도 푼다. */
    fun onRunStarted() {
        if (runActive) return
        runActive = true
        startedAtMs = SystemClock.elapsedRealtime()
        frozenElapsedMs = null
        dismissedThisRun = false
        show()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    /** 판 종료가 잡히면 호출. 최종 시간을 남긴 채 멈춘다. 숨기기를 누르기 전까지 그대로 둔다. */
    fun onRunFinished() {
        if (!runActive || startedAtMs == 0L) return
        runActive = false
        frozenElapsedMs = SystemClock.elapsedRealtime() - startedAtMs
        handler.removeCallbacks(tick)
        renderElapsed()
    }

    /** 숨기기 버튼. 다음 판이 시작될 때까지 다시 뜨지 않는다. */
    fun dismiss() {
        dismissedThisRun = true
        handler.removeCallbacks(tick)
        removeView()
    }

    /** 기능 중지. 세던 시간까지 모두 버린다. */
    fun shutdown() {
        handler.removeCallbacks(tick)
        removeView()
        startedAtMs = 0L
        frozenElapsedMs = null
        dismissedThisRun = false
        runActive = false
    }

    private fun show() {
        if (dismissedThisRun || rootView != null) return
        val metrics = context.resources.displayMetrics
        val h = metrics.heightPixels.coerceAtMost(metrics.widthPixels).toFloat()

        val padH = (h * 0.016f).toInt().coerceAtLeast(6)
        val padV = (h * 0.008f).toInt().coerceAtLeast(3)
        val textPx = (h * 0.034f).coerceIn(18f, 72f)
        val corner = h * 0.012f
        val stroke = (h * 0.0028f).toInt().coerceAtLeast(1)

        val limbusFont = runCatching { ResourcesCompat.getFont(context, R.font.limbus_body) }
            .getOrNull() ?: Typeface.DEFAULT

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            alpha = this@StopwatchOverlayManager.alpha
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = corner
                setColor(Color.parseColor("#FF1E1E26"))
                setStroke(stroke, Color.parseColor("#FFC9A96E"))
            }
        }

        val time = TextView(context).apply {
            typeface = limbusFont
            setTextColor(Color.parseColor("#FFF4DAA2"))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx)
            includeFontPadding = false
            text = "00:00"
        }
        container.addView(time)

        val close = TextView(context).apply {
            typeface = limbusFont
            text = "✕"
            setTextColor(Color.parseColor("#FFC9A96E"))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx * 0.78f)
            includeFontPadding = false
            // 손가락으로 누를 수 있도록 글자보다 넉넉하게
            setPadding(padH, padV, padV, padV)
            setOnClickListener { dismiss() }
        }
        container.addView(close)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // NOT_TOUCHABLE 을 빼야 숨기기 버튼이 눌린다. 대신 창을 글자 크기만큼만
            // 잡아서 게임 터치를 가리는 면적을 최소로 둔다.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            // 상단 자원 바(높이의 3~10%)를 가리지 않도록 그 아래에 둔다
            y = (h * 0.115f).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        runCatching { windowManager.addView(container, params) }
            .onFailure { return }

        rootView = container
        timeText = time
        renderElapsed()
    }

    private fun renderElapsed() {
        val view = timeText ?: return
        val elapsed = frozenElapsedMs ?: (SystemClock.elapsedRealtime() - startedAtMs)
        view.text = formatElapsed(elapsed)
        // 판이 끝나면 글자를 밝은 금색으로 바꿔 '기록이 멈췄다'는 걸 알린다
        view.setTextColor(
            if (frozenElapsedMs != null) Color.parseColor("#FFF7D070")
            else Color.parseColor("#FFF4DAA2")
        )
    }

    private fun removeView() {
        rootView?.let { v -> runCatching { windowManager.removeView(v) } }
        rootView = null
        timeText = null
    }

    companion object {
        /** 한 시간을 넘으면 H:MM:SS, 아니면 MM:SS. */
        fun formatElapsed(elapsedMs: Long): String {
            val total = (elapsedMs / 1000L).coerceAtLeast(0L)
            val hours = total / 3600L
            val minutes = (total % 3600L) / 60L
            val seconds = total % 60L
            return if (hours > 0L) {
                "%d:%02d:%02d".format(hours, minutes, seconds)
            } else {
                "%02d:%02d".format(minutes, seconds)
            }
        }
    }
}
