package app.zxtune.ui.visualizer

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.res.use
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import app.zxtune.R
import app.zxtune.analytics.Analytics
import app.zxtune.analytics.Sink
import app.zxtune.playback.PlaybackGeneration
import java.time.Duration
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockingDetails
import org.mockito.kotlin.mock
import org.robolectric.Robolectric.buildActivity
import org.robolectric.Robolectric.buildAttributeSet
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrackerPatternViewTest {
    private val key = PatternKey(PlaybackGeneration(1), 0)

    @Test
    fun `only overlays that drew report once on lifecycle destruction`() {
        val sink = mock<Sink>()
        val previous = ReflectionHelpers.getField<Sink?>(Analytics, "sink")
        ReflectionHelpers.setField(Analytics, "sink", sink)
        try {
            buildActivity(Activity::class.java).setup().use { activity ->
                val owner = object : LifecycleOwner {
                    override val lifecycle = LifecycleRegistry(this)
                }
                owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
                val host = FrameLayout(activity.get())
                activity.get().setContentView(host)
                val context = ContextThemeWrapper(host.context, R.style.CustomTheme)
                val layout = LayoutInflater.from(context).inflate(R.layout.visualizer, host, false)
                val spectrum = layout.findViewById<SpectrumAnalyzerView>(R.id.spectrum)
                val tracker = layout.findViewById<TrackerPatternView>(R.id.tracker_pattern)
                spectrum.bindLifecycle(owner)
                tracker.bindLifecycle(owner)
                createView().bindLifecycle(owner) // An unused Tracker must not report.
                val display = shadowOf(host.display)
                display.setRefreshRate(120f)
                host.addView(layout)
                tracker.setPadding(6, 7, 6, 7)
                tracker.layout(0, 0, 200, 100)
                tracker.render(VisualFrame.Tracker(listOf("00 ---"), 0, key))
                tracker.draw(TextCanvas(200, drawTimeMs = 10)) // Over budget at 120 Hz.
                host.removeView(layout)
                display.setRefreshRate(0f)
                host.addView(layout)
                val canvas = TextCanvas(200, drawTimeMs = 10)
                tracker.draw(canvas) // Within the default 60 Hz budget.
                host.removeView(layout)
                assertTrue(mockingDetails(sink).invocations.isEmpty())

                owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
                val events = mockingDetails(sink).invocations.map { it.rawArguments }
                assertEquals(
                    listOf("ui/visualizer/tracker"),
                    events.map { it[0] },
                )
                val arguments = events.single { it[0] == "ui/visualizer/tracker" }[1] as Array<*>
                val stats = arguments.filterIsInstance<Pair<*, *>>().toMap()
                assertEquals(
                    setOf("w", "h", "frames", "resync", "avg", "cols", "rows", "fontsize"),
                    stats.keys
                )
                assertEquals(188, stats["w"])
                assertEquals(86, stats["h"])
                assertEquals(2L, stats["frames"])
                assertEquals(1L, stats["resync"])
                assertEquals(10_000L, stats["avg"])
                val column = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
                    typeface = Typeface.MONOSPACE
                    textSize = canvas.textSize
                }.measureText("0")
                assertEquals((188 / column).toInt(), stats["cols"])
                assertTrue((stats["rows"] as Int) > 0)
                assertTrue((stats["fontsize"] as Int) > 0)
            }
        } finally {
            ReflectionHelpers.setField(Analytics, "sink", previous)
        }
    }

    @Test
    fun `visualizer layout reverses theme colors only on the selected row`() {
        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.CustomTheme
        )
        val view = LayoutInflater.from(context).inflate(R.layout.visualizer, null)
            .findViewById<TrackerPatternView>(R.id.tracker_pattern)
        view.visibility = View.VISIBLE
        view.layout(0, 0, 200, 100)
        val rows = listOf("00 ---", "01 ---")
        view.render(VisualFrame.Tracker(rows, 0, key))
        val canvas = TextCanvas(200)
        view.draw(canvas)

        val attrs = intArrayOf(android.R.attr.textColorPrimary, android.R.attr.colorBackground)
        context.obtainStyledAttributes(attrs).use {
            val text = it.getColor(0, Color.TRANSPARENT)
            val background = it.getColor(1, Color.TRANSPARENT)
            assertEquals(listOf(background, text), canvas.textColors)
            assertEquals(listOf(text or Color.BLACK), canvas.rectangleColors)
            view.render(VisualFrame.Tracker(rows, 1, key))
            val next = TextCanvas(200)
            view.draw(next)
            assertEquals(listOf(text, background), next.textColors)
        }
    }

    @Test
    fun `confirmed rows align immediately with the selector at both pattern edges`() {
        val view = createView().apply {
            setPadding(5, 6, 5, 14)
            layout(0, 0, 100, 100)
        }
        val rows = listOf("First", "Second")
        fun draw(): TextCanvas {
            val canvas = TextCanvas(100)
            view.draw(canvas)
            val highlighted = (0 until canvas.bitmap.height).filter {
                Color.alpha(canvas.bitmap.getPixel(50, it)) != 0
            }
            assertTrue(highlighted.isNotEmpty())
            assertEquals(46f, (highlighted.first() + highlighted.last() + 1) / 2f, 0.5f)
            assertEquals(255, Color.alpha(canvas.bitmap.getPixel(50, 46)))
            assertEquals(Color.TRANSPARENT, canvas.bitmap.getPixel(50, 10))
            assertEquals(rows, canvas.rows)
            return canvas
        }

        val first = VisualFrame.Tracker(rows, 0, key)
        view.render(first)
        val start = draw()
        assertEquals(46f, start.centers[0], 0.5f)
        view.render(first.copy(line = 1))
        assertEquals(46f, draw().centers[1], 0.5f)
    }

    @Test
    fun `font fits the widest row and grows again when the viewport widens`() {
        checkFontLimits(createView(), 6f, 14f)
        checkFontLimits(
            TrackerPatternView(
                ApplicationProvider.getApplicationContext(),
                buildAttributeSet()
                    .addAttribute(android.R.attr.textSize, "16sp")
                    .addAttribute(R.attr.trackerMinTextSize, "10sp")
                    .build(),
            ),
            10f,
            16f,
        )
    }

    private fun checkFontLimits(view: TrackerPatternView, minimum: Float, maximum: Float) {
        view.setPadding(6, 0, 6, 0)
        fun sp(value: Float) = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            value,
            view.resources.displayMetrics
        )
        val rows = listOf("Short", "Full tracker line ".repeat(5))
        val first = VisualFrame.Tracker(rows, 0, key)
        view.render(first)

        fun drawAtWidth(width: Int, trimmed: Boolean, centered: Boolean = false): Float {
            view.layout(0, 0, width, 100)
            val canvas = TextCanvas(width)
            view.draw(canvas)
            assertEquals(rows.first(), canvas.rows.first())
            if (trimmed) {
                assertTrue(canvas.rows.last().length in 1 until rows.last().length)
                assertTrue(rows.last().startsWith(canvas.rows.last()))
            } else {
                assertEquals(rows, canvas.rows)
            }
            assertTrue(canvas.widest <= width - 12)
            val left = if (centered) (width - canvas.widest) / 2f else 6f
            canvas.origins.forEach { assertEquals(left, it, 0.01f) }
            if (width == 1200) {
                assertEquals(Color.TRANSPARENT, canvas.bitmap.getPixel(7, 50))
                assertEquals(255, Color.alpha(canvas.bitmap.getPixel(width / 2, 50)))
            }
            return canvas.textSize
        }

        val minSize = drawAtWidth(150, trimmed = true)
        assertEquals(minSize, drawAtWidth(100, trimmed = true), 0f)
        assertEquals(sp(minimum), minSize, 0.01f)
        assertEquals(sp(maximum), drawAtWidth(1200, trimmed = false, centered = true), 0.01f)
        val sizingPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = (sp(minimum) + sp(maximum)) / 2
        }
        val intermediateWidth = sizingPaint.measureText(rows.last()).toInt() + 12
        val intermediate = drawAtWidth(intermediateWidth, trimmed = false)
        assertTrue(intermediate > sp(minimum) && intermediate < sp(maximum))
        sizingPaint.textSize = sp(minimum)
        val minimumHeight = ceil(sizingPaint.descent() - sizingPaint.ascent()).toInt()
        val minimumWidth = ceil(sizingPaint.measureText("0")).toInt() + 12
        fun drawSelection(width: Int, height: Int): List<Int> {
            view.layout(0, 0, width, height)
            val canvas = TextCanvas(width)
            view.draw(canvas)
            return canvas.rectangleColors
        }
        assertTrue(drawSelection(minimumWidth, minimumHeight).isNotEmpty())
        assertTrue(drawSelection(minimumWidth, minimumHeight - 1).isEmpty())
        assertTrue(drawSelection(minimumWidth - 1, minimumHeight).isEmpty())
        assertTrue(drawSelection(minimumWidth, minimumHeight).isNotEmpty())
    }

    private fun createView() = TrackerPatternView(
        ApplicationProvider.getApplicationContext(),
        buildAttributeSet().build(),
    )

    private class TextCanvas(
        width: Int,
        val bitmap: Bitmap =
            Bitmap.createBitmap(width, 100, Bitmap.Config.ARGB_8888),
        private val drawTimeMs: Long = 0,
    ) : Canvas(bitmap) {
        val rows = mutableListOf<String>()
        val centers = mutableListOf<Float>()
        val origins = mutableListOf<Float>()
        var textSize = 0f
        val textColors = mutableListOf<Int>()
        val rectangleColors = mutableListOf<Int>()
        var widest = 0f

        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {
            if (drawTimeMs != 0L) ShadowSystemClock.advanceBy(Duration.ofMillis(drawTimeMs))
            rectangleColors += paint.color
            super.drawRect(left, top, right, bottom, paint)
        }

        override fun drawText(
            text: String,
            start: Int,
            end: Int,
            x: Float,
            y: Float,
            paint: Paint
        ) {
            rows += text.substring(start, end)
            origins += x
            centers += y + (paint.ascent() + paint.descent()) / 2
            textSize = paint.textSize
            textColors += paint.color
            widest = maxOf(widest, paint.measureText(text, start, end))
        }
    }
}
