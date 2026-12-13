// app/src/main/java/com/abirhasanakib/rephraz/service/ReplacingIndicatorOverlay.kt
package com.abirhasanakib.rephraz.service

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator

/**
 * Tiny non-blocking `TYPE_ACCESSIBILITY_OVERLAY` progress spinner anchored beside the active
 * text field while an AI replacement is running (Item 1).
 *
 * Visual & interaction contract:
 * - Uses ONLY `WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY` (no SYSTEM_ALERT_WINDOW).
 * - Visible spinner is 18dp (within 16-20dp): mint (#8FE3C0) circle-arc on a small dark circle
 *   (#17171C with 1dp #26262D hairline), rotating continuously at 1 turn per 600ms.
 * - Invisible cancel touch area is 40dp x 40dp centered around the tiny spinner; tapping it
 *   invokes [onCancelTap] to abort the running request.
 * - Never steals focus (`FLAG_NOT_FOCUSABLE`) and never blocks typing outside its own 40dp box
 *   (`FLAG_NOT_TOUCH_MODAL`).
 * - Single-instance guarded: calling [show] while already shown updates placement in place
 *   without ever spawning a duplicate window.
 */
class ReplacingIndicatorOverlay(
    private val serviceContext: Context,
    private val onCancelTap: () -> Unit
) {

    companion object {
        private const val TAG = "ReplacingIndicator"
        private const val TOUCH_SIZE_DP = 40f
        private const val VISUAL_SIZE_DP = 18f
        private const val GAP_DP = 4f
        private const val EDGE_MARGIN_DP = 8f
        private const val LARGE_FIELD_THRESHOLD_DP = 140f
        private const val ROTATION_PERIOD_MS = 600L

        private val COLOR_CIRCLE_BG = Color.parseColor("#17171C")
        private val COLOR_CIRCLE_BORDER = Color.parseColor("#26262D")
        private val COLOR_MINT_ARC = Color.parseColor("#8FE3C0")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager: WindowManager? =
        runCatching { serviceContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager }.getOrNull()

    private var spinnerView: TinyArcSpinnerView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    @Volatile
    var isShowing: Boolean = false
        private set

    @Volatile
    var lastPlacement: ReplacingIndicatorPositioner.Placement? = null
        private set

    fun show(fieldBounds: ScreenRect?, imeBounds: ScreenRect? = null) {
        runOnMain {
            val placement = computePlacement(fieldBounds, imeBounds)
            lastPlacement = placement
            when (placement) {
                is ReplacingIndicatorPositioner.Placement.Hidden -> {
                    hideOnMain()
                }
                is ReplacingIndicatorPositioner.Placement.FallbackBottomCenter -> {
                    ServiceDiagnostics.log("INDICATOR_FALLBACK", "reason=${placement.reason}")
                    attachOrUpdateOnMain(placement.x, placement.y)
                }
                is ReplacingIndicatorPositioner.Placement.Anchored -> {
                    attachOrUpdateOnMain(placement.x, placement.y)
                }
            }
        }
    }

    fun updatePosition(fieldBounds: ScreenRect?, imeBounds: ScreenRect? = null) {
        runOnMain {
            if (!isShowing) return@runOnMain
            val placement = computePlacement(fieldBounds, imeBounds)
            lastPlacement = placement
            when (placement) {
                is ReplacingIndicatorPositioner.Placement.Hidden -> hideOnMain()
                is ReplacingIndicatorPositioner.Placement.FallbackBottomCenter -> {
                    // If bounds were lost mid-flight (e.g. app switched / scrolled off), hide
                    // rather than jumping to bottom-centre unexpectedly.
                    hideOnMain()
                }
                is ReplacingIndicatorPositioner.Placement.Anchored -> {
                    attachOrUpdateOnMain(placement.x, placement.y)
                }
            }
        }
    }

    fun hide() {
        runOnMain {
            hideOnMain()
        }
    }

    private fun computePlacement(
        fieldBounds: ScreenRect?,
        imeBounds: ScreenRect?
    ): ReplacingIndicatorPositioner.Placement {
        val (screenW, screenH, topInset, bottomInset) = readDisplayMetrics()
        return ReplacingIndicatorPositioner.compute(
            fieldBounds = fieldBounds,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            topInsetPx = topInset,
            bottomInsetPx = bottomInset,
            imeBounds = imeBounds,
            touchSizePx = dpToPx(TOUCH_SIZE_DP),
            gapPx = dpToPx(GAP_DP),
            edgeMarginPx = dpToPx(EDGE_MARGIN_DP),
            largeFieldHeightThresholdPx = dpToPx(LARGE_FIELD_THRESHOLD_DP)
        )
    }

    private fun attachOrUpdateOnMain(x: Int, y: Int) {
        val wm = windowManager ?: return
        val touchSizePx = dpToPx(TOUCH_SIZE_DP)
        val existingView = spinnerView
        val existingParams = layoutParams

        if (existingView != null && existingParams != null && isShowing) {
            if (existingParams.x != x || existingParams.y != y) {
                existingParams.x = x
                existingParams.y = y
                runCatching { wm.updateViewLayout(existingView, existingParams) }
                    .onFailure { e -> Log.w(TAG, "updateViewLayout failed", e) }
            }
            return
        }

        val view = TinyArcSpinnerView(
            context = serviceContext,
            touchSizePx = touchSizePx,
            visualSizePx = dpToPx(VISUAL_SIZE_DP).toFloat(),
            strokeWidthPx = dpToPx(2f).toFloat(),
            borderWidthPx = dpToPx(1f).toFloat()
        ).apply {
            contentDescription = "Cancel text replacement"
            isClickable = true
            setWillNotDraw(false)
            setOnClickListener {
                hideOnMain()
                onCancelTap()
            }
        }

        val params = WindowManager.LayoutParams(
            touchSizePx,
            touchSizePx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            title = "RephrazReplacingIndicator"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }

        runCatching {
            wm.addView(view, params)
            spinnerView = view
            layoutParams = params
            isShowing = true
            view.invalidate()
            view.startSpinning()
        }.onFailure { e ->
            Log.w(TAG, "Failed adding TYPE_ACCESSIBILITY_OVERLAY spinner", e)
            ServiceDiagnostics.log("INDICATOR_ERR", "${e.javaClass.simpleName}: ${e.message?.take(80)}")
            spinnerView = null
            layoutParams = null
            isShowing = false
        }
    }

    private fun hideOnMain() {
        val view = spinnerView
        spinnerView = null
        layoutParams = null
        isShowing = false
        if (view != null) {
            runCatching { view.stopSpinning() }
            runCatching { windowManager?.removeViewImmediate(view) }
                .onFailure {
                    runCatching { windowManager?.removeView(view) }
                }
        }
    }

    private data class DisplayMetricsSnapshot(
        val widthPx: Int,
        val heightPx: Int,
        val topInsetPx: Int,
        val bottomInsetPx: Int
    )

    private fun readDisplayMetrics(): DisplayMetricsSnapshot {
        val wm = windowManager
        if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = runCatching { wm.currentWindowMetrics }.getOrNull()
            if (metrics != null) {
                val bounds = metrics.bounds
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.statusBars() or
                        android.view.WindowInsets.Type.navigationBars()
                )
                return DisplayMetricsSnapshot(
                    widthPx = bounds.width(),
                    heightPx = bounds.height(),
                    topInsetPx = insets.top,
                    bottomInsetPx = insets.bottom
                )
            }
        }
        val dm = serviceContext.resources.displayMetrics
        val statusBarResId = serviceContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusBarHeight = if (statusBarResId > 0) {
            serviceContext.resources.getDimensionPixelSize(statusBarResId)
        } else {
            0
        }
        return DisplayMetricsSnapshot(
            widthPx = dm.widthPixels,
            heightPx = dm.heightPixels,
            topInsetPx = statusBarHeight,
            bottomInsetPx = 0
        )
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

    /**
     * Minimal custom view drawing ONLY a tiny 18dp dark circle + spinning mint (#8FE3C0) arc
     * centered inside its transparent 40dp cancel hit-target.
     */
    private class TinyArcSpinnerView(
        context: Context,
        private val touchSizePx: Int,
        private val visualSizePx: Float,
        strokeWidthPx: Float,
        borderWidthPx: Float
    ) : View(context) {

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_CIRCLE_BG
        }

        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = borderWidthPx
            color = COLOR_CIRCLE_BORDER
        }

        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeWidthPx
            strokeCap = Paint.Cap.ROUND
            color = COLOR_MINT_ARC
        }

        private val arcRect = RectF()
        private var sweepAngleOffset = 0f
        private var animator: ValueAnimator? = null

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(touchSizePx, touchSizePx)
        }

        fun startSpinning() {
            if (animator?.isRunning == true) return
            animator = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = ROTATION_PERIOD_MS
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    sweepAngleOffset = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun stopSpinning() {
            animator?.cancel()
            animator = null
        }

        override fun onDetachedFromWindow() {
            stopSpinning()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val outerRadius = (visualSizePx / 2f).coerceAtMost(minOf(cx, cy))

            // Small dark circle background + subtle 1dp border
            canvas.drawCircle(cx, cy, outerRadius, bgPaint)
            canvas.drawCircle(cx, cy, outerRadius - borderPaint.strokeWidth / 2f, borderPaint)

            // Spinning mint (#8FE3C0) circle-arc inside the dark circle
            val arcInset = outerRadius * 0.30f
            val arcRadius = (outerRadius - arcInset).coerceAtLeast(1f)
            arcRect.set(cx - arcRadius, cy - arcRadius, cx + arcRadius, cy + arcRadius)
            canvas.drawArc(arcRect, sweepAngleOffset, 240f, false, arcPaint)
        }
    }
}
