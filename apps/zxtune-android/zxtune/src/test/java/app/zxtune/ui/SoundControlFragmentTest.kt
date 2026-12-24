package app.zxtune.ui

import android.os.Bundle
import android.os.ResultReceiver
import android.support.v4.media.session.MediaControllerCompat
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SoundControlFragmentTest {
    @Test
    fun `missing reply times out and a late reply cannot complete the request`() = runTest {
        val controller = mock<MediaControllerCompat>()
        val params = Bundle()
        val request = async { controller.awaitParameterReply("request", params) }

        advanceUntilIdle()
        assertTrue(request.isCompleted)
        assertNull(request.await())

        val reply = argumentCaptor<ResultReceiver>()
        verify(controller).sendCommand(eq("request"), eq(params), reply.capture())
        reply.firstValue.send(0, Bundle())
        assertNull(request.await())
    }
}
