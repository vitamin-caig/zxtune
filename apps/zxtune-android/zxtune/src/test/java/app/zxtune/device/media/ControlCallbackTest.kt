package app.zxtune.device.media

import android.net.Uri
import android.os.Bundle
import android.os.ResultReceiver
import app.zxtune.MainService
import app.zxtune.playback.PlaybackParameters
import app.zxtune.playback.PlaybackService
import app.zxtune.playback.SearchSelection
import app.zxtune.playback.service.Playback
import app.zxtune.ui.MainDispatcherRule
import app.zxtune.use
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ControlCallbackTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule(UnconfinedTestDispatcher())

    @Test
    fun `play URI keeps root search distinct from missing search context`() {
        val service = mock<PlaybackService>()
        val uri = Uri.parse("test:/hit")
        val search = SearchSelection(Uri.EMPTY, "query", "session", 2)
        ControlCallback(RuntimeEnvironment.getApplication(), service).use {
            onPlayFromUri(uri, search.extras())
            onPlayFromUri(uri, Bundle())
        }
        verify(service).setNowPlaying(uri, search)
        verify(service).setNowPlaying(uri)
    }

    @Test
    fun `parameter commands reject invalid wire ids before calling playback`() {
        val service = mock<PlaybackService>()
        ControlCallback(RuntimeEnvironment.getApplication(), service).use {
            for (command in commands) {
                for (id in listOf(null, 0L, -1L, 0x100000L, 0x1_0000_0001L)) {
                    val receiver = mock<ResultReceiver>()
                    onCommand(command, parameters(id), receiver)
                    verify(receiver).send(-1, null)
                }
            }
        }
        verifyNoInteractions(service)
    }

    @Test
    fun `parameter commands pass the decoded playback id separately`() {
        val reads = mutableListOf<Playback.Id>()
        val writes = mutableListOf<Playback.Id>()
        val service = object : PlaybackService by mock<PlaybackService>() {
            override suspend fun getCurrentParameters(playbackId: Playback.Id, query: Bundle) =
                query.also { reads += playbackId }

            override suspend fun setCurrentParameters(playbackId: Playback.Id, values: Bundle) =
                true.also { writes += playbackId }
        }
        val parameters = parameters(0xfffffL)
        ControlCallback(RuntimeEnvironment.getApplication(), service).use {
            for (command in commands) {
                val receiver = mock<ResultReceiver>()
                onCommand(command, parameters, receiver)
                verify(receiver).send(0, parameters)
            }
        }
        assertEquals(listOf(Playback.Id(0xfffff)), reads)
        assertEquals(reads, writes)
    }

    private fun parameters(id: Long?) = Bundle().apply {
        id?.let { putLong(PlaybackParameters.KEY_PLAYBACK_ID, it) }
    }

    private companion object {
        val commands = listOf(
            MainService.COMMAND_GET_CURRENT_PARAMETERS,
            MainService.COMMAND_SET_CURRENT_PARAMETERS,
        )
    }
}
