package com.wangzan101.mika.cap.phone.a11y

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import java.util.concurrent.atomic.AtomicInteger

/**
 * Full-screen 360° glowing border shown via [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY]
 * while the agent is controlling the main screen in Accessibility-only mode.
 *
 * Matches OpenPhoneUse's BorderGlow palette and fading-ring geometry without blocking touches
 * or requiring the "Display over other apps" permission.
 */
internal object ScreenGlowOverlay {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refCount = AtomicInteger(0)
    private var view: GlowView? = null
    private var attachedTo: ScreenAccessibility? = null
    private val autoHide = Runnable { hideNow() }

    /** Duration after the last agent action before the glow fades out automatically. */
    private const val AUTO_HIDE_MS = 10_000L

    /** Shows (or refreshes the auto-hide timer of) the 360° glowing border. */
    fun pulse(service: ScreenAccessibility) {
        mainHandler.removeCallbacks(autoHide)
        mainHandler.post {
            showOnMain(service)
            mainHandler.postDelayed(autoHide, AUTO_HIDE_MS)
        }
    }

    /** Temporarily hides the overlay while taking a screenshot so the glow is never baked into vision input. */
    fun setTemporarilyHidden(hidden: Boolean) {
        mainHandler.post {
            view?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        }
    }

    /** Immediately removes the glow overlay (e.g., when Accessibility disconnects or a task ends). */
    fun hideNow() {
        mainHandler.removeCallbacks(autoHide)
        mainHandler.post {
            removeOnMain()
        }
    }

    private fun showOnMain(service: ScreenAccessibility) {
        if (ScreenAccessibility.instance.value !== service) return
        val existing = view
        if (existing != null && attachedTo === service) {
            existing.visibility = View.VISIBLE
            return
        }
        removeOnMain()
        runCatching {
            val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val glow = GlowView(service)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            wm.addView(glow, lp)
            view = glow
            attachedTo = service
            refCount.incrementAndGet()
        }
    }

    private fun removeOnMain() {
        val v = view ?: return
        val svc = attachedTo
        view = null
        attachedTo = null
        v.stopAnimation()
        if (svc != null) {
            runCatching {
                val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                wm.removeViewImmediate(v)
            }
        }
    }

    private class GlowView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val edgePx = 4f * density
        private val glowPx = 34f * density
        private val cornerPx = 40f * density
        private val glowSteps = 24
        private val rect = RectF()
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = edgePx
        }
        private val animator = ValueAnimator.ofFloat(0.55f, 1.0f).apply {
            duration = 1800L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                alpha = it.animatedValue as Float
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            animator.start()
        }

        override fun onDetachedFromWindow() {
            stopAnimation()
            super.onDetachedFromWindow()
        }

        fun stopAnimation() {
            animator.cancel()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0) {
                edgePaint.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(
                        Color.parseColor("#3D5CFF"),
                        Color.parseColor("#6FB4FF"),
                        Color.parseColor("#FFB38A"),
                        Color.parseColor("#8B6BFF"),
                        Color.parseColor("#3D5CFF"),
                    ),
                    null,
                    Shader.TileMode.CLAMP,
                )
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val stepPx = glowPx / glowSteps
            ringPaint.strokeWidth = stepPx + 0.5f
            for (i in 0 until glowSteps) {
                val inset = edgePx + i * stepPx + stepPx / 2f
                val falloff = 1f - i / glowSteps.toFloat()
                val ringAlpha = (0.34f * falloff * falloff * 255f).toInt().coerceIn(0, 255)
                ringPaint.color = Color.argb(ringAlpha, 0x5B, 0x78, 0xFF)
                rect.set(inset, inset, w - inset, h - inset)
                val r = (cornerPx - inset).coerceAtLeast(0f)
                canvas.drawRoundRect(rect, r, r, ringPaint)
            }
            val halfEdge = edgePx / 2f
            rect.set(halfEdge, halfEdge, w - halfEdge, h - halfEdge)
            canvas.drawRoundRect(rect, cornerPx, cornerPx, edgePaint)
        }
    }
}
