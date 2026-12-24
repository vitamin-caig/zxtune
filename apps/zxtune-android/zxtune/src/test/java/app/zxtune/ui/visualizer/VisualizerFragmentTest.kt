package app.zxtune.ui.visualizer

import android.app.Application
import android.os.Looper
import android.os.RemoteException
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.View
import androidx.fragment.app.FragmentFactory
import androidx.fragment.app.testing.FragmentScenario
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.zxtune.R
import app.zxtune.TestUtils.construct
import app.zxtune.core.Player
import app.zxtune.device.media.MediaModel
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
import app.zxtune.playback.stubs.VisualizerStub
import app.zxtune.preferences.Preferences
import app.zxtune.rpc.VisualizerProxy
import app.zxtune.ui.MainDispatcherRule
import app.zxtune.ui.VisualizerFragment
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class VisualizerFragmentTest {
    @Test
    fun `the saved fragment name can still be restored`() {
        val restored = FragmentFactory().instantiate(
            VisualizerFragment::class.java.classLoader!!,
            "app.zxtune.ui.VisualizerFragment",
        )
        assertTrue(restored is VisualizerFragment)
    }

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcher = MainDispatcherRule(dispatcher)

    @Test
    fun `tracker is the default and saved mode values keep their meaning`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = Preferences.getDataStore(app)
        val oldMode = prefs.getInt("ui.visualizer", -1)
        fun loadMode(saved: Int): VisualizerMode? {
            prefs.putInt("ui.visualizer", saved)
            val store = ViewModelStore()
            return try {
                val factory = ViewModelProvider.AndroidViewModelFactory.getInstance(app)
                val model = ViewModelProvider(store, factory)[VisualizerModeModel::class.java]
                await { model.mode.value != null }
                model.mode.value
            } finally {
                store.clear()
            }
        }
        try {
            assertEquals(VisualizerMode.TRACKER, loadMode(-1))
            assertEquals(VisualizerMode.OFF, loadMode(0))
            assertEquals(VisualizerMode.SPECTRUM, loadMode(1))
            assertEquals(VisualizerMode.TRACKER, loadMode(2))
        } finally {
            prefs.putInt("ui.visualizer", oldMode)
        }
    }

    @Test
    fun `independent wrappers share read locks by Binder endpoint`() = runTest {
        val binder = VisualizerProxy.getServer(VisualizerStub)
        val first = VisualizerProxy.getClient(binder)
        val second = VisualizerProxy.getClient(binder)
        val other = VisualizerProxy.getClient(VisualizerProxy.getServer(VisualizerStub))
        VisualizerReads.withSource(first) { reader ->
            VisualizerReads.withSource(second) { assertSame(reader, it) }
            VisualizerReads.withSource(other) { assertNotSame(reader, it) }
        }
    }

    @Test
    fun `replacement and recovery do not wait for retired Binder reads`() {
        val prefs = Preferences.getDataStore(ApplicationProvider.getApplicationContext())
        val oldMode = prefs.getInt("ui.visualizer", -1)
        prefs.putInt("ui.visualizer", VisualizerMode.TRACKER.ordinal)
        val oldRead = CountDownLatch(1)
        val newRead = CountDownLatch(1)
        val releaseReads = CountDownLatch(1)
        val releaseSpectrum = CountDownLatch(1)
        val nextPattern = CountDownLatch(1)
        val oldSource = Source(
            pattern = {
                oldRead.countDown()
                check(releaseReads.await(15, SECONDS))
                error("Retired tracking read failed")
            },
        )
        val spectrumReads = AtomicInteger()
        val replacement = Source(
            spectrum = {
                if (spectrumReads.incrementAndGet() == 1) {
                    throw RemoteException("Temporary spectrum failure")
                }
                newRead.countDown()
                check(releaseSpectrum.await(15, SECONDS))
            },
            pattern = { pattern ->
                if (pattern == 1) {
                    nextPattern.countDown()
                    check(releaseReads.await(15, SECONDS))
                }
                "00"
            },
        ).apply { state = null }
        val source = MutableStateFlow<Visualizer?>(oldSource.client())
        val playing = MutableStateFlow<PlaybackStateCompat?>(
            PlaybackStateCompat.Builder().setState(PlaybackStateCompat.STATE_PLAYING, 0, 1f).build()
        )
        try {
            construct<MediaModel> {
                on { visualizer } doReturn source
                on { playbackState } doReturn playing
                on { metadata } doReturn MutableStateFlow<MediaMetadataCompat?>(null)
                on { coverArt } doReturn MutableSharedFlow()
            }.use {
                FragmentScenario.launchInContainer(
                    VisualizerFragment::class.java,
                    themeResId = R.style.CustomTheme,
                ).use { scenario ->
                    try {
                        lateinit var stoppedSpectrum: View
                        scenario.onFragment { fragment ->
                            val view = fragment.requireView()
                            view.layout(0, 0, 400, 400)
                            val tracker = view.findViewById<TrackerPatternView>(
                                R.id.tracker_pattern
                            )
                            val spectrum = view.findViewById<View>(R.id.spectrum)
                            stoppedSpectrum = spectrum
                            await { oldRead.count == 0L }
                            // Stop the same view lifecycle without destroying the fragment view.
                            val owner = fragment.viewLifecycleOwner
                            val lifecycle = owner.lifecycle as LifecycleRegistry
                            lifecycle.currentState = Lifecycle.State.CREATED
                            assertEquals(View.GONE, spectrum.visibility)
                            assertEquals(View.GONE, tracker.visibility)
                            source.value = replacement.client()
                            lifecycle.currentState = Lifecycle.State.RESUMED
                            assertSame(owner, fragment.viewLifecycleOwner)
                            await { newRead.count == 0L }

                            replacement.state = POSITION
                            await { tracker.visibility == View.VISIBLE }
                            assertEquals("VisualizerMode: TRACKER", view.contentDescription)
                            assertEquals(View.GONE, spectrum.visibility)

                            val playingState = playing.value
                            playing.value = PlaybackStateCompat.Builder()
                                .setState(PlaybackStateCompat.STATE_STOPPED, 0, 0f).build()
                            dispatcher.scheduler.runCurrent()
                            assertEquals(View.GONE, tracker.visibility)
                            assertEquals(View.GONE, spectrum.visibility)
                            dispatcher.scheduler.advanceTimeBy(250)
                            dispatcher.scheduler.runCurrent()
                            assertEquals(View.GONE, tracker.visibility)
                            assertEquals(View.GONE, spectrum.visibility)
                            assertEquals(
                                VisualizerMode.TRACKER.ordinal,
                                prefs.getInt("ui.visualizer", -1)
                            )
                            playing.value = playingState
                            releaseSpectrum.countDown()
                            await { tracker.visibility == View.VISIBLE }
                            fragment.setIsVisible(false)
                            await { tracker.visibility == View.GONE }
                            assertEquals(View.GONE, spectrum.visibility)
                            fragment.setIsVisible(true)
                            await { tracker.visibility == View.VISIBLE }

                            replacement.state =
                                POSITION.copy(position = POSITION.position.copy(pattern = 1))
                            await { nextPattern.count == 0L }
                            // Keep the last valid view while waiting for new rows.
                            assertEquals(View.VISIBLE, tracker.visibility)
                            assertEquals(View.GONE, spectrum.visibility)
                            assertEquals("VisualizerMode: TRACKER", view.contentDescription)

                            view.performClick() // Tracker -> Off
                            await {
                                spectrum.visibility == View.GONE &&
                                    view.contentDescription == "VisualizerMode: OFF"
                            }
                            val directReads = AtomicInteger()
                            source.value = Source(spectrum = {
                                directReads.incrementAndGet()
                            }).client()
                            view.performClick() // Off -> Spectrum
                            await { directReads.get() >= 2 }
                            await { spectrum.visibility == View.VISIBLE }
                            playing.value = PlaybackStateCompat.Builder()
                                .setState(PlaybackStateCompat.STATE_STOPPED, 0, 0f).build()
                            dispatcher.scheduler.runCurrent()
                            assertEquals(View.GONE, spectrum.visibility)
                            assertEquals(View.GONE, tracker.visibility)
                            playing.value = playingState
                            await { spectrum.visibility == View.VISIBLE }
                            await {
                                prefs.getInt("ui.visualizer", -1) ==
                                    VisualizerMode.SPECTRUM.ordinal
                            }

                            view.performClick() // Spectrum -> Tracker
                            view.performClick() // Tracker -> Off
                            await {
                                prefs.getInt("ui.visualizer", -1) ==
                                    VisualizerMode.OFF.ordinal
                            }
                            await { spectrum.visibility == View.GONE }
                            view.performClick() // Off -> Spectrum
                            await { spectrum.visibility == View.VISIBLE }
                        }
                        scenario.moveToState(Lifecycle.State.CREATED)
                        assertEquals(View.GONE, stoppedSpectrum.visibility)
                        scenario.moveToState(Lifecycle.State.RESUMED)
                        lateinit var stoppedTracker: View
                        scenario.onFragment { fragment ->
                            val view = fragment.requireView()
                            val spectrum = view.findViewById<View>(R.id.spectrum)
                            await { spectrum.visibility == View.VISIBLE }
                            stoppedTracker = view.findViewById(R.id.tracker_pattern)
                            view.performClick() // Spectrum -> Tracker
                            await { stoppedTracker.visibility == View.VISIBLE }
                        }
                        scenario.moveToState(Lifecycle.State.CREATED)
                        assertEquals(View.GONE, stoppedTracker.visibility)
                        scenario.moveToState(Lifecycle.State.RESUMED)
                        scenario.onFragment { fragment ->
                            val view = fragment.requireView()
                            view.layout(0, 0, 400, 400)
                            val tracker = view.findViewById<View>(R.id.tracker_pattern)
                            await { tracker.visibility == View.VISIBLE }
                        }
                    } finally {
                        releaseReads.countDown()
                        releaseSpectrum.countDown()
                    }
                }
            }
        } finally {
            prefs.putInt("ui.visualizer", oldMode)
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + SECONDS.toNanos(4)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            dispatcher.scheduler.advanceTimeBy(50)
            Thread.sleep(1)
        }
        assertTrue(condition())
    }

    private class Source(
        private val spectrum: () -> Unit = {},
        private val pattern: (Int) -> String = { "00" },
    ) : Visualizer {
        fun client() = VisualizerProxy.getClient(VisualizerProxy.getServer(this))

        @Volatile
        var state: TrackingState? = POSITION

        override fun getSpectrum(levels: ByteArray) {
            spectrum()
            levels.fill(0)
        }
        override fun getTrackingState() = state
        override fun getPatternPresentation(generation: TrackingState.Generation, pattern: Int) =
            this.pattern(pattern)
    }

    private companion object {
        val POSITION =
            TrackingState(TrackingState.Generation(1), Player.TrackPosition(0, 0, 0, 6, 0, 3))
    }
}
