package app.zxtune.ui.visualizer

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.os.RemoteException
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
import app.zxtune.coverart.ImageSource
import app.zxtune.device.media.MediaModel
import app.zxtune.playback.PlaybackParameters
import app.zxtune.playback.TrackingState
import app.zxtune.playback.Visualizer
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
    fun `blocked visualizer does not delay other collectors on restart`() {
        val prefs = Preferences.getDataStore(ApplicationProvider.getApplicationContext())
        val oldMode = prefs.getInt("ui.visualizer", -1)
        prefs.putInt("ui.visualizer", VisualizerMode.TRACKER.ordinal)
        val oldRead = CountDownLatch(1)
        val newRead = CountDownLatch(1)
        val releaseReads = CountDownLatch(1)
        val releaseSpectrum = CountDownLatch(1)
        val art = MutableSharedFlow<ImageSource>()
        val oldSource = Source(
            pattern = { pattern ->
                if (pattern == 1) {
                    oldRead.countDown()
                    check(releaseReads.await(15, SECONDS))
                }
                "old row"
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
            pattern = { "00" },
        ).apply { state = null }
        val source = MutableStateFlow<Visualizer?>(oldSource.client())
        val playing = MutableStateFlow<PlaybackStateCompat?>(playbackState(playing = true))
        try {
            construct<MediaModel> {
                on { visualizer } doReturn source
                on { playbackState } doReturn playing
                on { coverArt } doReturn art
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
                            await { tracker.visibility == View.VISIBLE }
                            oldSource.state = POSITION.copy(
                                position = POSITION.position.copy(pattern = 1),
                            )
                            await { oldRead.count == 0L }
                            assertEquals(View.VISIBLE, tracker.visibility)
                            await { art.subscriptionCount.value == 1 }
                            // Stop the same view lifecycle without destroying the fragment view.
                            val owner = fragment.viewLifecycleOwner
                            val lifecycle = owner.lifecycle as LifecycleRegistry
                            lifecycle.currentState = Lifecycle.State.CREATED
                            assertEquals(View.GONE, spectrum.visibility)
                            assertEquals(View.GONE, tracker.visibility)
                            await { art.subscriptionCount.value == 0 }
                            source.value = replacement.client()
                            lifecycle.currentState = Lifecycle.State.RESUMED
                            assertSame(owner, fragment.viewLifecycleOwner)
                            await { art.subscriptionCount.value == 1 }
                            view.contentDescription = null
                            view.performClick() // Tracker -> Off
                            await { view.contentDescription == "VisualizerMode: OFF" }
                            view.performClick() // Off -> Spectrum
                            await { view.contentDescription == "VisualizerMode: SPECTRUM" }
                            view.performClick() // Spectrum -> Tracker
                            await { view.contentDescription == "VisualizerMode: TRACKER" }
                            assertEquals(0, spectrumReads.get())
                            releaseReads.countDown()
                            await { newRead.count == 0L }
                            assertEquals(View.GONE, tracker.visibility)

                            releaseSpectrum.countDown()
                            replacement.state = POSITION
                            await { tracker.visibility == View.VISIBLE }
                            assertEquals("VisualizerMode: TRACKER", view.contentDescription)
                            assertEquals(View.GONE, spectrum.visibility)

                            val playingState = playing.value
                            playing.value = playbackState(playing = false)
                            dispatcher.scheduler.runCurrent()
                            assertEquals(View.VISIBLE, tracker.visibility)
                            assertEquals(View.GONE, spectrum.visibility)
                            dispatcher.scheduler.advanceTimeBy(250)
                            dispatcher.scheduler.runCurrent()
                            assertEquals(View.VISIBLE, tracker.visibility)
                            assertEquals(View.GONE, spectrum.visibility)
                            assertEquals(
                                VisualizerMode.TRACKER.ordinal,
                                prefs.getInt("ui.visualizer", -1)
                            )
                            playing.value = playingState
                            await { tracker.visibility == View.VISIBLE }
                            fragment.setIsVisible(false)
                            await { tracker.visibility == View.GONE }
                            assertEquals(View.GONE, spectrum.visibility)
                            fragment.setIsVisible(true)
                            await { tracker.visibility == View.VISIBLE }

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
                            playing.value = playbackState(playing = false)
                            dispatcher.scheduler.runCurrent()
                            assertEquals(View.VISIBLE, spectrum.visibility)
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

        fun playbackState(playing: Boolean) = PlaybackStateCompat.Builder()
            .setExtras(Bundle().apply {
                putLong(PlaybackParameters.KEY_PLAYBACK_ID, POSITION.generation.value.toLong())
            })
            .setState(
                if (playing) {
                    PlaybackStateCompat.STATE_PLAYING
                } else {
                    PlaybackStateCompat.STATE_STOPPED
                },
                0,
                if (playing) 1f else 0f,
            ).build()
    }
}
