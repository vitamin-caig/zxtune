package app.zxtune.ui.visualizer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.res.use
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.zxtune.R
import app.zxtune.analytics.Analytics
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

private const val DEFAULT_REFRESH_RATE = 60f

class TrackerPatternView(context: Context, attrs: AttributeSet) : View(context, attrs) {
    private fun sp(size: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics)

    private val patternStyle = context.obtainStyledAttributes(
        attrs,
        R.styleable.TrackerPatternView
    ).use {
        val maxTextSize = it.getDimension(R.styleable.TrackerPatternView_android_textSize, sp(14f))
            .takeIf { size -> size > 0f } ?: sp(14f)
        val minTextSize = it.getDimension(R.styleable.TrackerPatternView_trackerMinTextSize, sp(6f))
            .let { size -> if (size > 0f) size else sp(6f) }.coerceAtMost(maxTextSize)
        Style(
            maxTextSize,
            minTextSize,
            it.getColor(R.styleable.TrackerPatternView_android_textColor, Color.WHITE),
            it.getColor(R.styleable.TrackerPatternView_android_colorBackground, Color.BLACK),
        )
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        typeface = Typeface.MONOSPACE
        color = patternStyle.textColor
    }
    private val highlight = Paint().apply { color = patternStyle.textColor or Color.BLACK }

    private val minRowHeight = text.run {
        textSize = patternStyle.minTextSize
        ceil(descent() - ascent()).coerceAtLeast(1f)
    }
    private val metrics = text.fontMetrics
    private val minColumnWidth = ceil(text.measureText("0")).coerceAtLeast(1f)
    private val maxRowHeight = text.run {
        textSize = patternStyle.maxTextSize
        descent() - ascent()
    }
    private var rowHeight = minRowHeight
    private var measuredRows: List<String>? = null
    private var measuredWidth = 0
    private var measuredHeight = 0
    private var paneWidth = 0f
    private var rowEnds = IntArray(0)
    private var frame: VisualFrame.Tracker? = null
    private var columnWidth = minColumnWidth
    private var frameBudget = drawBudget(DEFAULT_REFRESH_RATE)
    private var draws = 0L
    private var slowDraws = 0L
    private var totalDrawTime = Duration.ZERO
    private val reporter = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = reportStatistics()
    }

    internal fun bindLifecycle(owner: LifecycleOwner) {
        owner.lifecycle.addObserver(reporter)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val refreshRate = if (Build.VERSION.SDK_INT >= 17) display?.refreshRate else null
        frameBudget = drawBudget(refreshRate?.takeIf { it > 0f } ?: DEFAULT_REFRESH_RATE)
    }

    internal fun render(next: VisualFrame.Tracker) {
        isVisible = true
        if (frame == next) return
        frame = next
        invalidate()
    }

    internal fun hide() {
        frame = null
        measuredRows = null
        rowEnds = IntArray(0)
        isVisible = false
    }

    private fun fitText(rows: List<String>, availableWidth: Int, availableHeight: Int) {
        if (measuredRows == rows && measuredWidth == availableWidth &&
            measuredHeight == availableHeight
        ) {
            measuredRows = rows
            return
        }
        measuredRows = rows
        measuredWidth = availableWidth
        measuredHeight = availableHeight
        text.textSize = patternStyle.maxTextSize
        val widest = rows.maxOf { text.measureText(it) }
        val scale = minOf(
            1f,
            availableHeight / maxRowHeight,
            availableWidth / maxOf(1f, widest)
        )
        text.textSize = (patternStyle.maxTextSize * scale).coerceAtLeast(patternStyle.minTextSize)
        if (text.textSize > patternStyle.minTextSize &&
            rows.any { text.measureText(it) > availableWidth }) {
            var low = patternStyle.minTextSize
            var high = text.textSize
            repeat(8) {
                val size = (low + high) / 2f
                text.textSize = size
                if (rows.any { text.measureText(it) > availableWidth }) high = size else low = size
            }
            text.textSize = low
        }
        paneWidth = if (scale == 1f && widest > 0f) widest else availableWidth.toFloat()
        rowEnds = IntArray(rows.size) { index ->
            val row = rows[index]
            if (text.measureText(row) <= paneWidth) return@IntArray row.length
            val end = text.breakText(row, true, paneWidth, null)
            if (end in 1 until row.length && row[end - 1] in '\uD800'..'\uDBFF') end - 1 else end
        }
        text.getFontMetrics(metrics)
        rowHeight = ceil(metrics.descent - metrics.ascent).coerceIn(1f, availableHeight.toFloat())
        columnWidth = text.measureText("0")
    }

    override fun onDraw(canvas: Canvas) {
        val (rows, line) = frame ?: return
        val right = width - paddingRight
        val bottom = height - paddingBottom
        if (right - paddingLeft < minColumnWidth || bottom - paddingTop < minRowHeight) return
        val started = drawTimeNs()
        fitText(rows, right - paddingLeft, bottom - paddingTop)
        val left = (paddingLeft + right - paneWidth) / 2f
        val centerTop = (paddingTop + bottom - rowHeight) / 2f
        val firstRow = line - (centerTop - paddingTop) / rowHeight
        val endRow = line + (bottom - centerTop) / rowHeight
        canvas.save()
        canvas.clipRect(paddingLeft, paddingTop, right, bottom)
        canvas.drawRect(
            left,
            centerTop,
            left + paneWidth,
            centerTop + rowHeight,
            highlight
        )
        val textColor = text.color
        for (index in floor(firstRow).toInt().coerceAtLeast(0) until
            ceil(endRow).toInt().coerceAtMost(rows.size)
        ) {
            val top = centerTop + (index - line) * rowHeight
            text.color = if (index == line) patternStyle.selectedTextColor else textColor
            canvas.drawText(rows[index], 0, rowEnds[index], left, top - metrics.ascent, text)
        }
        text.color = textColor
        canvas.restore()
        val elapsed = (drawTimeNs() - started).nanoseconds
        ++draws
        if (elapsed > frameBudget) ++slowDraws
        totalDrawTime += elapsed
    }

    private class Style(
        val maxTextSize: Float,
        val minTextSize: Float,
        val textColor: Int,
        val selectedTextColor: Int,
    )

    private fun reportStatistics() {
        if (draws == 0L) return
        Analytics.sendEvent(
            "ui/visualizer/tracker",
            "w" to measuredWidth,
            "h" to measuredHeight,
            "frames" to draws,
            "resync" to slowDraws,
            "avg" to totalDrawTime.inWholeNanoseconds / draws / 1_000,
            "cols" to (measuredWidth / columnWidth).toInt(),
            "rows" to (measuredHeight / rowHeight).toInt(),
            "fontsize" to text.textSize.roundToInt(),
        )
    }
}

private fun drawBudget(refreshRate: Float) = (1.seconds.inWholeNanoseconds / refreshRate.toDouble())
    .toLong().nanoseconds

private fun drawTimeNs() = if (Build.VERSION.SDK_INT >= 17) {
    SystemClock.elapsedRealtimeNanos()
} else {
    System.nanoTime()
}
