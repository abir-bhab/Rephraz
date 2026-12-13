// app/src/main/java/com/abirhasanakib/rephraz/service/CommandErrorOverlay.kt
package com.abirhasanakib.rephraz.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Floating dark error card (`TYPE_ACCESSIBILITY_OVERLAY`) matching final Screen 28 (Command Error).
 *
 * - Shown briefly over the active app when an inline command fails (e.g. offline, bad key, limit).
 * - Uses ONLY `TYPE_ACCESSIBILITY_OVERLAY` (no `SYSTEM_ALERT_WINDOW`).
 * - Dark card `#17171C`, 24dp radius, 1dp `#E88A8A` 50% border, 20dp `#E88A8A` error icon,
 *   15sp `#E88A8A` message text. No Apply/Cancel buttons; never touches the user's text.
 * - Auto-dismisses after [AUTO_DISMISS_MS] (3.5 seconds) or on tap.
 */
class CommandErrorOverlay(
    private val serviceContext: Context
) {

    companion object {
        private const val TAG = "CommandErrorOverlay"
        private const val AUTO_DISMISS_MS = 3_500L
        private const val CARD_RADIUS_DP = 24f
        private const val HORIZONTAL_MARGIN_DP = 20f
        private const val BOTTOM_MARGIN_DP = 88f

        private val COLOR_CARD_BG = Color.parseColor("#17171C")
        private val COLOR_DANGER = Color.parseColor("#E88A8A")
        private val COLOR_DANGER_BORDER = Color.argb(128, 0xE8, 0x8A, 0x8A)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager: WindowManager? =
        runCatching { serviceContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager }.getOrNull()

    private var rootView: View? = null
    private var dismissRunnable: Runnable? = null

    @Volatile
    var isShowing: Boolean = false
        private set

    fun show(message: String, onFallback: (() -> Unit)? = null) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        runOnMain {
            showOnMain(clean, onFallback)
        }
    }

    fun hide() {
        runOnMain {
            hideOnMain()
        }
    }

    private fun showOnMain(message: String, onFallback: (() -> Unit)?) {
        val wm = windowManager
        if (wm == null) {
            onFallback?.invoke()
            return
        }

        hideOnMain()

        val card = buildCardView(message)
        val horizontalMarginPx = dpToPx(HORIZONTAL_MARGIN_DP)
        val screenWidthPx = readScreenWidthPx()
        val cardWidthPx = (screenWidthPx - horizontalMarginPx * 2).coerceAtLeast(dpToPx(240f))

        val params = WindowManager.LayoutParams(
            cardWidthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dpToPx(BOTTOM_MARGIN_DP)
            title = "RephrazCommandError"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        runCatching {
            wm.addView(card, params)
            rootView = card
            isShowing = true
            val runnable = Runnable { hideOnMain() }
            dismissRunnable = runnable
            mainHandler.postDelayed(runnable, AUTO_DISMISS_MS)
        }.onFailure { e ->
            Log.w(TAG, "Failed adding TYPE_ACCESSIBILITY_OVERLAY error card", e)
            rootView = null
            isShowing = false
            onFallback?.invoke()
        }
    }

    private fun hideOnMain() {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null
        val view = rootView
        rootView = null
        isShowing = false
        if (view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
                .onFailure { runCatching { windowManager?.removeView(view) } }
        }
    }

    private fun buildCardView(message: String): View {
        val padH = dpToPx(20f)
        val padV = dpToPx(12f)
        val iconSize = dpToPx(20f)
        val gap = dpToPx(12f)

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(CARD_RADIUS_DP).toFloat()
            setColor(COLOR_CARD_BG)
            setStroke(dpToPx(1f), COLOR_DANGER_BORDER)
        }

        val container = LinearLayout(serviceContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            setPadding(padH, padV, padH, padV)
            isClickable = true
            contentDescription = message
            setOnClickListener { hideOnMain() }
        }

        val iconView = ErrorCircleIconView(serviceContext, iconSize).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                marginEnd = gap
            }
        }

        val textView = TextView(serviceContext).apply {
            text = message
            setTextColor(COLOR_DANGER)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setLineSpacing(0f, 1.25f)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }

        container.addView(iconView)
        container.addView(textView)
        return container
    }

    private fun readScreenWidthPx(): Int {
        val wm = windowManager
        if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = runCatching { wm.currentWindowMetrics.bounds }.getOrNull()
            if (bounds != null && bounds.width() > 0) {
                return bounds.width()
            }
        }
        return serviceContext.resources.displayMetrics.widthPixels.coerceAtLeast(320)
    }

    private fun dpToPx(dp: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            serviceContext.resources.displayMetrics
        ).toInt().coerceAtLeast(1)

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private class ErrorCircleIconView(
        context: Context,
        private val sizePx: Int
    ) : View(context) {

        private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_DANGER
        }

        private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = COLOR_CARD_BG
            strokeCap = Paint.Cap.ROUND
            strokeWidth = (sizePx * 0.12f).coerceAtLeast(2f)
        }

        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_CARD_BG
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(sizePx, sizePx)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(cx, cy) * 0.92f
            canvas.drawCircle(cx, cy, r, circlePaint)
            canvas.drawLine(cx, cy - r * 0.42f, cx, cy + r * 0.12f, markPaint)
            canvas.drawCircle(cx, cy + r * 0.42f, (r * 0.13f).coerceAtLeast(1.5f), dotPaint)
        }
    }
}
