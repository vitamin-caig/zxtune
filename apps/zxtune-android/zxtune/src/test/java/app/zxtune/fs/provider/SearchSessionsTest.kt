package app.zxtune.fs.provider

import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SearchSessionsTest {
    @Test
    fun `failed generation remains readable but does not pin a retry`() = runTest {
        var attempts = 0
        val key = SearchSessions.Key(Uri.EMPTY, "query")
        val sessions = SearchSessions(this) { _, _ ->
            if (++attempts == 1) throw kotlinx.coroutines.CancellationException("source ended")
        }
        val old = sessions.attach("playback", key)
        runCurrent()
        assertEquals(SearchSessions.Status.Failed("source ended"), sessions.read(old, 0, 1)?.status)
        val fresh = sessions.attach("browser", key)
        runCurrent()
        assertNotEquals(old.sessionId, fresh.sessionId)
        assertEquals(SearchSessions.Status.Complete, sessions.read(fresh, 0, 1)?.status)
        sessions.detach(old)
        assertEquals(fresh.sessionId, sessions.attach("second", key).sessionId)
        assertEquals(2, attempts)
    }

    @Test
    fun `fresh store cannot accept a token from a retired instance`() = runTest {
        val key = SearchSessions.Key(Uri.EMPTY, "query")
        val old = SearchSessions(this) { _, _ -> }.attach("client", key, "attempt")
        val replacement = SearchSessions(this) { _, _ -> }
        val fresh = replacement.attach("client", key, "attempt")
        assertNotEquals(old.sessionId, fresh.sessionId)
        assertNull(replacement.read(old, 0, 1))
    }

    private val key = SearchSessions.Key(Uri.parse("schema:/dir"), "query")
    private val hit = Schema.Content.File(
        Uri.parse("schema:/dir/hit"),
        "hit",
        "",
        null,
        "",
        Schema.Content.File.Type.UNKNOWN
    )

    @Test
    fun `clients share ordered hits without consuming them and can join after completion`() =
        runTest {
            var runs = 0
            val finish = CompletableDeferred<Unit>()
            val sessions = SearchSessions(this) { _, append ->
                ++runs
                append(hit)
                finish.await()
                append(hit)
            }
            val browser = sessions.attach("browser", key)
            val player = sessions.attach("player", key)
            runCurrent()
            assertEquals(browser.sessionId, player.sessionId)
            assertEquals(listOf(hit), sessions.read(browser, 0, 1)?.hits)
            assertEquals(listOf(hit), sessions.read(player, 0, 1)?.hits)
            sessions.detach(browser)
            finish.complete(Unit)
            runCurrent()
            assertEquals(listOf(hit), sessions.read(player, 1, 1)?.hits)
            val reopened = sessions.attach("browser", key)
            assertEquals(player.sessionId, reopened.sessionId)
            assertEquals(SearchSessions.Status.Complete, sessions.read(reopened, 0, 2)?.status)
            assertEquals(listOf(hit, hit), sessions.read(reopened, 0, 2)?.hits)
            assertEquals(1, runs)
        }

    @Test
    fun `replaced lease cannot detach its successor and last detach cancels the worker`() =
        runTest {
            var stopped = 0
            val sessions = SearchSessions(this) { _, _ ->
                try {
                    awaitCancellation()
                } finally {
                    ++stopped
                }
            }
            val old = sessions.attach("browser", key)
            val replacement = sessions.attach("browser", key)
            assertEquals(old.sessionId, replacement.sessionId)
            sessions.detach(old)
            assertEquals(SearchSessions.Status.Running, sessions.read(replacement, 0, 1)?.status)
            runCurrent()
            sessions.detach(replacement)
            assertNull(sessions.read(replacement, 0, 1))
            runCurrent()
            assertEquals(1, stopped)
            val fresh = sessions.attach("browser", key)
            assertNotEquals(old.sessionId, fresh.sessionId)
            sessions.detach(fresh)
        }
}
