package io.github.stashboy.aa.pwned.ui.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup

/**
 * A fixed cols x rows grid that positions each child at its own cell. Each child carries its
 * [HomeItem] as its tag; the item's (cellX, cellY) is the single source of truth for placement, so
 * the host can move an item by mutating the tag and calling [requestLayout]. The layout also knows
 * how to turn a pixel point into a cell ([cellForPoint]) and can highlight a target cell during a
 * drag, which is all the host needs to implement phone-style drag-and-drop on top of it.
 */
class LauncherCellLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = 0
) : ViewGroup(context, attrs, defStyle) {

    var cols: Int = 5
        set(value) { field = value.coerceAtLeast(1); requestLayout() }
    var rows: Int = 3
        set(value) { field = value.coerceAtLeast(1); requestLayout() }

    private var highlight: Pair<Int, Int>? = null
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    init { setWillNotDraw(false) }

    fun cellWidth(): Int = if (cols > 0) (width - paddingLeft - paddingRight) / cols else 0
    fun cellHeight(): Int = if (rows > 0) (height - paddingTop - paddingBottom) / rows else 0

    /** Maps a point in this view's coordinates to a grid cell, clamped to the grid. */
    fun cellForPoint(x: Float, y: Float): Pair<Int, Int> {
        val cw = cellWidth().coerceAtLeast(1)
        val ch = cellHeight().coerceAtLeast(1)
        val col = ((x - paddingLeft) / cw).toInt().coerceIn(0, cols - 1)
        val row = ((y - paddingTop) / ch).toInt().coerceIn(0, rows - 1)
        return col to row
    }

    fun setHighlight(cell: Pair<Int, Int>?) {
        if (highlight != cell) { highlight = cell; invalidate() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val cw = if (cols > 0) (w - paddingLeft - paddingRight) / cols else 0
        val ch = if (rows > 0) (h - paddingTop - paddingBottom) / rows else 0
        val cwSpec = MeasureSpec.makeMeasureSpec(cw.coerceAtLeast(0), MeasureSpec.EXACTLY)
        val chSpec = MeasureSpec.makeMeasureSpec(ch.coerceAtLeast(0), MeasureSpec.EXACTLY)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != GONE) child.measure(cwSpec, chSpec)
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cw = cellWidth()
        val ch = cellHeight()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val item = child.tag as? HomeItem ?: continue
            val left = paddingLeft + item.cellX * cw
            val top = paddingTop + item.cellY * ch
            child.layout(left, top, left + cw, top + ch)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        highlight?.let { (cx, cy) ->
            val cw = cellWidth()
            val ch = cellHeight()
            val left = (paddingLeft + cx * cw).toFloat()
            val top = (paddingTop + cy * ch).toFloat()
            val inset = (cw * 0.06f)
            rect.set(left + inset, top + inset, left + cw - inset, top + ch - inset)
            canvas.drawRoundRect(rect, inset, inset, highlightPaint)
        }
        super.dispatchDraw(canvas)
    }

    override fun generateDefaultLayoutParams(): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
}
