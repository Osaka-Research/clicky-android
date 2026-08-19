package com.harvest.clicky

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.GradientDrawable.OVAL
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import com.harvest.clicky.model.AppState
import kotlin.math.abs

/**
 * Draws two overlay windows on top of every app:
 *  - a draggable push-to-talk bubble (touch equivalent of the Windows global hotkey)
 *  - a non-touchable pointing dot that flies to Claude's detected screen coordinates
 */
class OverlayController(
    private val context: Context,
    private val onPushToTalkDown: () -> Unit,
    private val onPushToTalkUp: () -> Unit,
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var dotContainer: FrameLayout? = null
    private var dotView: View? = null
    private var labelView: TextView? = null
    private var dotParams: WindowManager.LayoutParams? = null
    private var dotAnimator: ValueAnimator? = null

    private val overlayType =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    fun showBubble() {
        if (bubbleView != null) return

        val size = dp(64)
        val bubble = View(context).apply {
            background = circleDrawable("#2196F3")
        }

        val params = WindowManager.LayoutParams(
            size, size,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 200
        }

        var downX = 0f; var downY = 0f
        var startX = 0; var startY = 0
        var dragged = false

        bubble.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    dragged = false
                    onPushToTalkDown()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) {
                        dragged = true
                        params.x = startX + dx
                        params.y = startY + dy
                        wm.updateViewLayout(v, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    onPushToTalkUp()
                    true
                }
                else -> false
            }
        }

        wm.addView(bubble, params)
        bubbleView = bubble
        bubbleParams = params
    }

    fun setBubbleState(state: AppState) {
        val color = when (state) {
            AppState.IDLE -> "#2196F3"
            AppState.LISTENING -> "#F44336"
            AppState.PROCESSING -> "#FF9800"
            AppState.SPEAKING -> "#E91E63"
        }
        bubbleView?.background = circleDrawable(color)
    }

    fun hideBubble() {
        bubbleView?.let { runCatching { wm.removeView(it) } }
        bubbleView = null
        bubbleParams = null
    }

    // ── Pointing dot ─────────────────────────────────────────────────────

    private fun ensureDot() {
        if (dotContainer != null) return

        val container = FrameLayout(context)
        val dot = View(context).apply { background = circleDrawable("#2196F3", dp(18)) }
        val label = TextView(context).apply {
            setTextColor("#FFFFFF".toColorInt())
            textSize = 13f
            setShadowLayer(4f, 0f, 0f, "#000000".toColorInt())
            alpha = 0f
        }

        val dotLp = FrameLayout.LayoutParams(dp(18), dp(18))
        val labelLp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(22)
            leftMargin = -dp(20)
        }

        container.addView(dot, dotLp)
        container.addView(label, labelLp)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0; y = 0
        }

        wm.addView(container, params)
        dotContainer = container
        dotView = dot
        labelView = label
        dotParams = params
    }

    /** Flies the dot to physical screen (x, y) with a short eased animation, then shows [label] for 3s. */
    fun pointTo(x: Int, y: Int, label: String) {
        ensureDot()
        val params = dotParams ?: return
        val container = dotContainer ?: return

        dotAnimator?.cancel()

        val startX = params.x
        val startY = params.y
        val targetX = x - dp(9)
        val targetY = y - dp(9)

        val distance = Math.hypot((targetX - startX).toDouble(), (targetY - startY).toDouble())
        val duration = (500 + (distance / 4).coerceAtMost(900.0)).toLong()

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = OvershootInterpolator(0.6f)
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                params.x = (startX + (targetX - startX) * t).toInt()
                params.y = (startY + (targetY - startY) * t).toInt()
                runCatching { wm.updateViewLayout(container, params) }
            }
        }
        dotAnimator = animator
        animator.start()

        labelView?.text = label
        labelView?.animate()?.alpha(1f)?.setDuration(150)?.withEndAction {
            labelView?.postDelayed({
                labelView?.animate()?.alpha(0f)?.setDuration(300)?.start()
            }, 3000)
        }?.start()
    }

    fun hideDot() {
        dotAnimator?.cancel()
        dotContainer?.let { runCatching { wm.removeView(it) } }
        dotContainer = null
        dotView = null
        labelView = null
        dotParams = null
    }

    fun releaseAll() {
        hideBubble()
        hideDot()
    }

    private fun circleDrawable(colorHex: String, sizeDp: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = OVAL
            setColor(colorHex.toColorInt())
            if (sizeDp != null) setSize(sizeDp, sizeDp)
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()
}
