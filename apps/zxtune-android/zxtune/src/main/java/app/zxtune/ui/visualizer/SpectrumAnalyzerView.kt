/**
 * @file
 * @brief Visualizer view component
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.ui.visualizer

import android.content.Context
import android.content.res.TypedArray
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.os.Build
import android.util.AttributeSet
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.ColorInt
import androidx.core.content.res.use
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.zxtune.Logger
import app.zxtune.R
import app.zxtune.analytics.Analytics
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val LOG = Logger("SpectrumAnalyzer")

class SpectrumAnalyzerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : SurfaceView(context, attrs, defStyleAttr) {
    private val visualizer = context.theme.obtainStyledAttributes(
        attrs,
        R.styleable.AnalyzerView,
        defStyleAttr,
        0
    ).use {
        createSpectrumVisualizer(it)
    }
    private val surfaceLock = Mutex(true)
    private val drawLock = Mutex()
    private val pendingSize = AtomicReference<Rect?>()
    private var animation: Animation? = null
    private val reporter = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = reportStatistics()
    }

    private val statistics = FrameStatistics()
    private val callback = object : SurfaceHolder.Callback {
        private var sized = false

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            val padLeft = paddingLeft
            val padRight = paddingRight
            val padTop = paddingTop
            val padBottom = paddingBottom
            val padHorizontal = padLeft + padRight
            val padVertical = padTop + padBottom
            val visibleRect = if (padHorizontal < w && padVertical < h) {
                Rect(padLeft, padTop, w - padRight, h - padBottom)
            } else {
                Rect(0, 0, w, h)
            }
            LOG.d { "surfaceChanged(${w}x$h visible=$visibleRect)" }
            pendingSize.set(visibleRect)
            animation?.wake?.trySend(Unit)
            if (!sized) {
                sized = true
                surfaceLock.unlock()
            }
        }

        override fun surfaceCreated(holder: SurfaceHolder) {
            LOG.d { "surfaceCreated" }
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            if (sized) {
                runBlocking { surfaceLock.lock() }
                sized = false
            }
            LOG.d { "surfaceDestroyed" }
        }
    }
    private val vblank = object {
        private var lastFrameTime = 0L

        suspend fun sync() {
            val now = now()
            val passed = now - lastFrameTime
            if (passed < FRAME_BUDGET_US) {
                delay((FRAME_BUDGET_US - passed) / 1_000)
            }
            lastFrameTime = now()
        }

        private fun now() = System.nanoTime() / 1_000
    }

    init {
        setZOrderOnTop(true)
        setLayerType(LAYER_TYPE_HARDWARE, null)
        holder.run {
            setFormat(PixelFormat.TRANSPARENT)
            addCallback(callback)
        }
    }

    private fun createSpectrumVisualizer(a: TypedArray) = SpectrumVisualizer(
        barColor = a.getColor(R.styleable.AnalyzerView_spectrumBarsColor, 0xffffff),
        maxBarsCount = a.getInteger(R.styleable.AnalyzerView_spectrumMaxBarsCount, 48),
        minBarWidth = a.getDimensionPixelSize(R.styleable.AnalyzerView_spectrumMinBarWidth, 3)
    )

    internal val spectrumCapacity
        get() = visualizer.maxBarsCount

    internal fun render(frame: VisualFrame.Spectrum) {
        if (animation?.continuity != frame.continuity) clear()
        val run = animation ?: startAnimation(frame.continuity) ?: return
        isVisible = true
        run.motion.accept(frame)
        run.wake.trySend(Unit)
    }

    internal fun hide() {
        clear()
        isVisible = false
    }

    private fun clear() {
        animation?.job?.cancel()
        animation = null
    }

    internal fun bindLifecycle(owner: LifecycleOwner) {
        owner.lifecycle.addObserver(reporter)
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }

    private fun startAnimation(continuity: Long): Animation? {
        val scope = findViewTreeLifecycleOwner()?.lifecycleScope ?: return null
        return Animation(continuity, SpectrumMotion(spectrumCapacity)).also { run ->
            animation = run
            run.job = scope.launch(Dispatchers.Default) {
                var previous = System.nanoTime()
                var lastPost: Long? = null
                while (true) {
                    if (run.wake.tryReceive().isFailure) {
                        run.wake.receive()
                        previous = System.nanoTime()
                        lastPost = null
                    }
                    var moving: Boolean
                    do {
                        moving = drawLock.withLock {
                            vblank.sync()
                            surfaceLock.withLock {
                                ensureActive()
                                pendingSize.getAndSet(null)?.let {
                                    visualizer.sizeChanged(it)
                                    lastPost = null
                                }
                                val now = System.nanoTime()
                                val needsRedraw = run.motion.advance(now - previous)
                                previous = now
                                val posted = holder.onCanvas { canvas ->
                                    canvas.drawColor(0, PorterDuff.Mode.CLEAR)
                                    visualizer.draw(canvas, run.motion.levels)
                                }
                                val intervalUs = if (posted) {
                                    val postedAt = System.nanoTime()
                                    val resized = pendingSize.get() != null
                                    val interval = if (resized) null else lastPost
                                    lastPost = postedAt.takeUnless { resized }
                                    interval?.let { (postedAt - it) / 1_000 }
                                } else {
                                    lastPost = null
                                    null
                                }
                                statistics.record(
                                    visualizer.bars,
                                    visualizer.visibleRect.width(),
                                    visualizer.visibleRect.height(),
                                    posted,
                                    intervalUs,
                                )
                                needsRedraw
                            }
                        }
                    } while (moving)
                }
            }
        }
    }

    private class Animation(val continuity: Long, val motion: SpectrumMotion) {
        val wake = Channel<Unit>(Channel.CONFLATED)
        var job: Job? = null
    }

    internal class SpectrumMotion(capacity: Int) {
        private val lock = Any()
        private val target = ByteArray(capacity)
        val levels = FloatArray(capacity)

        fun accept(frame: VisualFrame.Spectrum) = synchronized(lock) {
            frame.copyLevelsTo(target)
        }

        fun advance(elapsedNanos: Long): Boolean = synchronized(lock) {
            val fall = elapsedNanos / 1_000_000_000f * 60f
            var moving = false
            for (idx in levels.indices) {
                val level = maxOf(target[idx].toFloat(), levels[idx] - fall)
                levels[idx] = level
                target[idx] = 0
                moving = moving || level > 0f
            }
            moving
        }
    }

    private fun reportStatistics() {
        val (bars, width, height, frames, resync, avgDuration) = statistics.snapshot() ?: return
        LOG.d {
            "$frames@${avgDuration}uS done, $resync lost"
        }
        Analytics.sendEvent(
            "ui/visualizer",
            "bars" to bars,
            "w" to width,
            "h" to height,
            "frames" to frames,
            "resync" to resync,
            "avg" to avgDuration,
            "hw" to useHardwareCanvas,
        )
    }

    internal class FrameStatistics {
        private var bars = 0
        private var width = 0
        private var height = 0
        private var frames = 0
        private var resync = 0
        private var totalDuration = 0L
        private var measuredFrames = 0

        @Synchronized
        fun record(bars: Int, width: Int, height: Int, posted: Boolean, intervalUs: Long?) {
            this.bars = bars
            this.width = width
            this.height = height
            if (!posted) return
            ++frames
            if (intervalUs != null) {
                if (intervalUs > FRAME_BUDGET_US) {
                    ++resync
                } else {
                    totalDuration += intervalUs
                    ++measuredFrames
                }
            }
        }

        @Synchronized
        fun snapshot() = if (frames == 0) {
            null
        } else {
            Statistics(
                bars,
                width,
                height,
                frames,
                resync,
                totalDuration / measuredFrames.coerceAtLeast(1),
            )
        }
    }

    internal data class Statistics(
        val bars: Int,
        val width: Int,
        val height: Int,
        val frames: Int,
        val resync: Int,
        val avgDuration: Long,
    )

    companion object {
        const val UPDATE_FPS = 30
        private const val FRAME_BUDGET_US = 1_000_000L / UPDATE_FPS
    }
}

private class SpectrumVisualizer(
    @ColorInt barColor: Int,
    val maxBarsCount: Int,
    private val minBarWidth: Int
) {
    var bars = maxBarsCount
        private set
    val visibleRect = Rect()
    private val barRect = Rect()
    private val paint = Paint().apply {
        color = barColor
    }
    private var barWidth = minBarWidth

    fun sizeChanged(visible: Rect) {
        visibleRect.set(visible)
        barRect.bottom = visibleRect.bottom
        val width = visibleRect.width()
        barWidth = max(width / maxBarsCount, minBarWidth)
        bars = max(width / barWidth, 1)
    }

    fun draw(canvas: Canvas, levels: FloatArray) {
        barRect.left = visibleRect.left
        barRect.right = barRect.left + barWidth - BAR_PADDING
        val height = visibleRect.height()
        for (idx in 0 until minOf(bars, levels.size)) {
            val level = levels[idx]
            if (level > 0) {
                barRect.top = visibleRect.top + height - (level * height / MAX_LEVEL).toInt()
                canvas.drawRect(barRect, paint)
            }
            barRect.offset(barWidth, 0)
        }
    }

    companion object {
        private const val MAX_LEVEL = 100
        private const val BAR_PADDING = 1
    }
}

private val useHardwareCanvas
    get() = Build.VERSION.SDK_INT >= 26

private val SurfaceHolder.canvas: Canvas?
    get() = if (useHardwareCanvas) lockHardwareCanvas() else lockCanvas()

internal fun SurfaceHolder.onCanvas(block: (Canvas) -> Unit): Boolean = runCatching {
    val canvas = canvas ?: return false
    try {
        block(canvas)
    } finally {
        unlockCanvasAndPost(canvas)
    }
}.onFailure {
    LOG.w(it) { "Failed to draw on canvas" }
}.isSuccess
