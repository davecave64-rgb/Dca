package fr.solarpa.app

import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pages côte à côte qui suivent le doigt : on voit la page qui s'en va et celle qui arrive.
 * Chaque enfant direct est une page plein écran.
 */
class SwipePager @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {

    var onPageChanged: ((Int) -> Unit)? = null
    var currentPage = 0
        private set

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity * 4
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var dragging = false
    private var velocity: VelocityTracker? = null
    private var animator: ValueAnimator? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val cw = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(cw, ch)
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        for (i in 0 until childCount) getChildAt(i).layout(i * w, 0, (i + 1) * w, b - t)
        if (animator?.isRunning != true) scrollTo(currentPage * w, 0)
    }

    private val maxScroll get() = (childCount - 1).coerceAtLeast(0) * width

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; lastX = ev.x
                dragging = false
                animator?.cancel()
                velocity?.recycle(); velocity = VelocityTracker.obtain()
                velocity?.addMovement(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(ev)
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dx) > slop && abs(dx) > abs(dy) * 1.3f) {
                    dragging = true
                    lastX = ev.x
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) settle(0f)   // si une animation a été interrompue
            }
        }
        return dragging
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        velocity?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_MOVE -> {
                dragging = true
                val dx = lastX - ev.x
                lastX = ev.x
                scrollTo((scrollX + dx).roundToInt().coerceIn(0, maxScroll), 0)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocity?.computeCurrentVelocity(1000)
                val vx = velocity?.xVelocity ?: 0f
                velocity?.recycle(); velocity = null
                dragging = false
                settle(vx)
            }
        }
        return true
    }

    /** Termine le geste : page suivante si le doigt a été lancé ou a dépassé la moitié. */
    private fun settle(vx: Float) {
        if (width == 0) return
        val target = when {
            vx < -minFling -> currentPage + 1
            vx > minFling -> currentPage - 1
            else -> ((scrollX.toFloat() / width)).roundToInt()
        }.coerceIn(0, (childCount - 1).coerceAtLeast(0))
        goTo(target)
    }

    fun goTo(page: Int, animate: Boolean = true) {
        val target = page.coerceIn(0, (childCount - 1).coerceAtLeast(0))
        val changed = target != currentPage
        currentPage = target
        animator?.cancel()
        val end = target * width
        if (!animate || width == 0) {
            scrollTo(end, 0)
        } else {
            animator = ValueAnimator.ofInt(scrollX, end).apply {
                duration = (180 + abs(end - scrollX) * 160L / width.coerceAtLeast(1)).coerceAtMost(340)
                interpolator = DecelerateInterpolator()
                addUpdateListener { scrollTo(it.animatedValue as Int, 0) }
                start()
            }
        }
        if (changed) onPageChanged?.invoke(target)
    }

    override fun shouldDelayChildPressedState() = true
}
