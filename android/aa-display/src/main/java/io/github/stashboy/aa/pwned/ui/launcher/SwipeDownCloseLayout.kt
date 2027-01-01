package io.github.stashboy.aa.pwned.ui.launcher

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView

/**
 * The App Library container. It supports a FLUID downward drag-to-dismiss: the drawer follows the
 * finger (its translationY tracks the drag) and, on release, the host settles it open or closed with
 * a smooth animation via [onSettle]. The drag is intercepted ONLY when the inner app list ([list]) is
 * scrolled to the top, so a normal list scroll is never hijacked. The mirror has no nav bar / back,
 * so this (plus swipe-up on Home and the Home button) is how the drawer is dismissed.
 */
class SwipeDownCloseLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = 0
) : LinearLayout(context, attrs, defStyle) {

    /** Called on release with the current translationY; the host animates to open or closed. */
    var onSettle: ((currentTranslationY: Float) -> Unit)? = null
    var list: RecyclerView? = null

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawY = 0f
    private var downX = 0f
    private var dragging = false

    private fun atTop(): Boolean = list?.canScrollVertically(-1) != true

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downRawY = ev.rawY; downX = ev.x; dragging = false }
            MotionEvent.ACTION_MOVE -> {
                val dy = ev.rawY - downRawY
                if (atTop() && dy > slop && dy > Math.abs(ev.x - downX)) { dragging = true; return true }
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (dragging) { translationY = (ev.rawY - downRawY).coerceAtLeast(0f); return true }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) { dragging = false; onSettle?.invoke(translationY); return true }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) { dragging = false; onSettle?.invoke(translationY); return true }
            }
        }
        return dragging
    }
}
