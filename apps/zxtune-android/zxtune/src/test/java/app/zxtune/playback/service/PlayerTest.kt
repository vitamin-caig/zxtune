package app.zxtune.playback.service

import app.zxtune.TimeStamp
import app.zxtune.playback.service.SourceToken.nextTimeline
import app.zxtune.playback.service.SourceToken.withPlayback
import app.zxtune.sound.CHANNELS_COUNT
import app.zxtune.sound.FrameIndex
import app.zxtune.sound.FramesCount
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmBuffer
import app.zxtune.sound.PcmTarget
import app.zxtune.sound.SamplesCount
import java.io.IOException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerTest {
    @Test
    fun `clean end keeps the drained position and settles without failure`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 4)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        val settlement = settlements.single()
        assertEquals(Player.RunId(1), settlement.runId)
        assertNull(settlement.failure)
        assertEquals(source.token, settlement.audiblePosition?.token)
        assertEquals(TimeStamp.fromMilliseconds(8), settlement.audiblePosition?.time)
        assertEquals(1, target.started)
        assertTrue(target.stopped >= 1)

        player.close()
        assertEquals(1, target.released)
    }

    @Test
    fun `source failure settles after accepted PCM is drained`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 5, framesPerChunk = 2, failAfter = 1)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        val settlement = settlements.single()
        assertEquals("render failed", settlement.failure?.message)
        assertEquals(TimeStamp.fromMilliseconds(2), settlement.audiblePosition?.time)

        player.close()
    }

    @Test
    fun `stop during drain wins over a source failure`() = runTest {
        val target = FakeTarget(RATE).apply {
            primeFrames = 16
            pollStepFrames = 1
        }
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 2, failAfter = 1)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        runCurrent()
        assertTrue(target.writeCalls > 1)
        assertTrue(settlements.isEmpty())

        player.stop(Player.RunId(1))
        advanceUntilIdle()

        assertNull(settlements.single().failure)
        player.close()
    }

    @Test
    fun `stop during target teardown does not replace the drained source failure`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 2, failAfter = 1)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()
        target.onStop = { player.stop(Player.RunId(1)) }

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        assertEquals("render failed", settlements.single().failure?.message)
        player.close()
    }

    @Test
    fun `unexpected source cancellation settles as a source failure`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 2, failAfter = 1)
        val cancellation = CancellationException("dependency cancelled")
        source.pullCancellation = cancellation
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        val settlement = settlements.single()
        assertEquals(cancellation, settlement.failure?.cause)
        assertEquals(TimeStamp.fromMilliseconds(2), settlement.audiblePosition?.time)
        player.close()
    }

    @Test
    fun `sink failure stops output and prevents reuse`() = runTest {
        val target = FakeTarget(RATE).apply { failWrite = IOException("sink failed") }
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 2)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        val settlement = settlements.single()
        assertEquals("sink failed", settlement.failure?.message)
        assertTrue(target.stopped >= 1)

        assertFalse(player.start(Player.RunId(2)) { settlements += it })
        advanceUntilIdle()
        assertEquals(1, settlements.size)

        player.close()
    }

    @Test
    fun `stop settles without failure and stops the target`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 2)
        val gate = CompletableDeferred<Unit>().also { source.gate = it }
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()
        assertEquals(1, target.started)

        player.stop(Player.RunId(1))
        gate.complete(Unit)
        advanceUntilIdle()

        val settlement = settlements.single()
        assertEquals(Player.RunId(1), settlement.runId)
        assertNull(settlement.failure)
        assertTrue(target.stopped >= 1)

        player.close()
    }

    @Test
    fun `short writes are retried until the slice is accepted`() = runTest {
        val target = FakeTarget(RATE).apply { acceptLimit = CHANNELS_COUNT }
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 4)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        val settlement = settlements.single()
        assertNull(settlement.failure)
        assertTrue(target.writeCalls >= 4)
        assertEquals(TimeStamp.fromMilliseconds(4), settlement.audiblePosition?.time)

        player.close()
    }

    @Test
    fun `head inside a blocking write proves only the consumed prefix`() = runTest {
        val target = FakeTarget(RATE).apply { acceptLimit = 2 * CHANNELS_COUNT }
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 4).apply {
            pauseAfter = 1
            gate = CompletableDeferred()
            spectra = listOf(listOf(snapshot(2, 20), snapshot(4, 40)))
        }
        val player = createPlayer(source, target)
        val id = Player.RunId(1)
        val duringWrites = mutableListOf<Player.Position?>()
        val spectraDuringWrites = mutableListOf<Int>()
        val spectraInAcceptedPrefix = mutableListOf<Int>()
        val matches = mutableListOf<Player.Position>()
        target.onWrite = {
            target.fixedHead = target.writtenFrames - 1
            val read = FutureTask {
                val position = player.readPosition(id, source.token)
                target.fixedHead = target.writtenFrames
                val bands = player.readSpectrum(id, ByteArray(1))
                if (target.writtenFrames == 4L) {
                    target.fixedHead = 2
                    val levels = ByteArray(1)
                    assertEquals(1, player.readSpectrum(id, levels))
                    spectraInAcceptedPrefix += levels[0].toInt()
                }
                position to bands
            }
            Thread(read).start()
            val (position, bands) = read.get(2, TimeUnit.SECONDS)
            duringWrites += position
            spectraDuringWrites += bands
            target.fixedHead = null
        }

        assertTrue(player.start(id) {})
        player.watchTransition(id, source.token, matches::add)
        runCurrent()

        assertEquals(listOf(source.position(1), source.position(3)), duringWrites)
        assertEquals(listOf(0, 0), spectraDuringWrites)
        assertEquals(listOf(20), spectraInAcceptedPrefix)
        assertEquals(listOf(source.position(2)), matches)
        target.fixedHead = 4
        val levels = ByteArray(1)
        assertEquals(1, player.readSpectrum(id, levels))
        assertArrayEquals(byteArrayOf(40), levels)
        player.close()
    }

    @Test
    fun `spectrum stays hidden until the head reaches its window end`() = runTest {
        val target = FakeTarget(RATE).apply { fixedHead = 3 }
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 4).apply {
            pauseAfter = 1
            gate = CompletableDeferred()
            spectra = listOf(listOf(snapshot(4, 40)))
        }
        val player = createPlayer(source, target)
        val id = Player.RunId(1)
        try {
            assertTrue(player.start(id) {})
            runCurrent()
            assertEquals(4L, target.writtenFrames)

            val levels = ByteArray(1)
            assertEquals(0, player.readSpectrum(id, levels))
            target.fixedHead = 4
            assertEquals(1, player.readSpectrum(id, levels))
            assertArrayEquals(byteArrayOf(40), levels)
        } finally {
            player.close()
        }
    }

    @Test
    fun `spectrum resolves only the matching accepted range after buffers are reused`() = runTest {
        val target = FakeTarget(RATE).apply { fixedHead = 0 }
        val source = FakeSource(RATE, chunks = 3, framesPerChunk = 2).apply {
            sliceTokens = listOf(token, token.nextTimeline(), token.nextTimeline())
            spectra = listOf(listOf(snapshot(2, 10, 30, 50)), listOf(snapshot(2, 60)), null)
        }
        val player = createPlayer(source, target)
        val id = Player.RunId(1)
        try {
            assertTrue(player.start(id) {})
            runCurrent()
            assertTrue(target.writtenFrames > 6) // Real data and accepted padding.
            val levels = ByteArray(2)
            assertEquals(0, player.readSpectrum(id, levels))
            target.fixedHead = 2
            assertEquals(2, player.readSpectrum(id, levels))
            assertArrayEquals(byteArrayOf(10, 50), levels)
            assertEquals(0, player.readSpectrum(Player.RunId(2), levels))

            target.fixedHead = 3
            assertEquals(0, player.readSpectrum(id, levels))
            target.fixedHead = 4
            val oversized = ByteArray(97) { -1 }
            assertEquals(96, player.readSpectrum(id, oversized))
            assertTrue(oversized.take(96).all { it == 60.toByte() })
            assertEquals((-1).toByte(), oversized.last())
            assertEquals(0, player.readSpectrum(id, ByteArray(0)))

            for (head in listOf(5L, 6L, 7L)) {
                target.fixedHead = head
                assertEquals(0, player.readSpectrum(id, levels))
            }
        } finally {
            player.close()
        }
        assertEquals(0, player.readSpectrum(id, ByteArray(2)))
    }

    @Test
    fun `unavailable head falls back for position but never for spectrum`() = runTest {
        val target = FakeTarget(RATE).apply { supportsHead = false }
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 2).apply {
            pauseAfter = 1
            gate = CompletableDeferred()
            spectra = listOf(listOf(snapshot(2, 40)))
        }
        val player = createPlayer(source, target)
        val id = Player.RunId(1)
        try {
            assertTrue(player.start(id) {})
            runCurrent()
            val levels = ByteArray(1)
            assertEquals(source.position(2), player.readPosition(id, source.token))
            assertEquals(0, player.readSpectrum(id, levels))
            target.supportsHead = true
            assertEquals(1, player.readSpectrum(id, levels))
            assertArrayEquals(byteArrayOf(40), levels)
            target.failHeadAfter = target.headCalls
            assertEquals(0, player.readSpectrum(id, levels))
        } finally {
            player.close()
        }
    }

    @Test
    fun `history follows route capacity without clamping the head`() = runTest {
        val target = FakeTarget(RATE, bufferSamples = 8).apply {
            capacityFrames = FramesCount(8)
            fixedHead = 0
        }
        val source = FakeSource(RATE, chunks = 4, framesPerChunk = 4).apply {
            pauseAfter = 3
            gate = CompletableDeferred()
            spectra = listOf(listOf(snapshot(1, 10)), emptyList(), emptyList(), emptyList())
        }
        val player = createPlayer(source, target)
        val id = Player.RunId(1)

        assertTrue(player.start(id) {})
        runCurrent()
        assertEquals(12L, target.writtenFrames)
        assertEquals(source.position(0), player.readPosition(id, source.token))
        val levels = ByteArray(1)
        target.fixedHead = 1
        assertEquals(1, player.readSpectrum(id, levels))

        target.capacityFrames = FramesCount(4)
        source.gate?.complete(Unit)
        runCurrent()
        assertEquals(16L, target.writtenFrames)
        assertNull(player.readPosition(id, source.token))
        assertEquals(0, player.readSpectrum(id, levels))
        target.fixedHead = 8
        assertEquals(source.position(8), player.readPosition(id, source.token))
        assertEquals(0, player.readSpectrum(id, levels))
        target.fixedHead = 9
        assertEquals(1, player.readSpectrum(id, levels))
        assertArrayEquals(byteArrayOf(10), levels)
        target.fixedHead = 17
        assertNull(player.readPosition(id, source.token))
        player.close()
    }

    @Test
    fun `spectrum at each head is independent of slice and write sizes`() = runTest {
        val totalFrames = 12
        val snapshots = listOf(snapshot(4, 40), snapshot(6, 60), snapshot(10, 80), snapshot(12, 90))
        suspend fun readHeads(framesPerSlice: Int, writeLimit: Int): List<Int> {
            val slices = totalFrames / framesPerSlice
            val target = FakeTarget(RATE, bufferSamples = framesPerSlice * CHANNELS_COUNT).apply {
                capacityFrames = FramesCount(totalFrames)
                acceptLimit = writeLimit * CHANNELS_COUNT
                fixedHead = 0
            }
            val source = FakeSource(RATE, chunks = slices, framesPerChunk = framesPerSlice).apply {
                pauseAfter = slices
                gate = CompletableDeferred()
                spectra = List(slices) { slice ->
                    val start = slice * framesPerSlice
                    snapshots.filter {
                        it.endFrameOffset > start && it.endFrameOffset <= start + framesPerSlice
                    }.map { it.copy(endFrameOffset = it.endFrameOffset - start) }
                }
            }
            val player = createPlayer(source, target)
            val id = Player.RunId(1)
            try {
                assertTrue(player.start(id) {})
                runCurrent()
                assertEquals(totalFrames.toLong(), target.writtenFrames)
                return List(totalFrames + 2) { head ->
                    target.fixedHead = head.toLong()
                    val levels = ByteArray(1)
                    if (player.readSpectrum(id, levels) == 1) levels[0].toInt() else 0
                }
            } finally {
                player.close()
            }
        }
        val expected = listOf(0, 0, 0, 0, 40, 40, 60, 60, 60, 60, 80, 80, 90, 0)
        assertEquals(expected, readHeads(framesPerSlice = 6, writeLimit = 6))
        assertEquals(expected, readHeads(framesPerSlice = 3, writeLimit = 2))
    }

    @Test
    fun `blocked maximum write cannot evict the played snapshot or expose a pending one`() =
        runTest {
            val target = FakeTarget(RATE, bufferSamples = 8).apply {
                capacityFrames = FramesCount(8)
                fixedHead = 1
            }
            val source = FakeSource(RATE, chunks = 5, framesPerChunk = 4).apply {
                pauseAfter = 4
                gate = CompletableDeferred()
                spectra = listOf(
                    listOf(snapshot(1, 10)),
                    emptyList(),
                    emptyList(),
                    listOf(snapshot(1, 40))
                )
            }
            val player = createPlayer(source, target)
            val id = Player.RunId(1)
            val levels = ByteArray(1)
            val duringWrite = mutableListOf<Int>()
            target.onWrite = {
                if (target.writtenFrames == 16L) {
                    target.fixedHead = 1
                    duringWrite +=
                        if (player.readSpectrum(id, levels) == 1) levels[0].toInt() else 0
                    target.fixedHead = 13
                    duringWrite += player.readSpectrum(id, levels)
                }
            }
            try {
                assertTrue(player.start(id) {})
                runCurrent()
                assertEquals(16L, target.writtenFrames)
                assertEquals(listOf(10, 0), duringWrite)
                assertEquals(1, player.readSpectrum(id, levels))
                assertArrayEquals(byteArrayOf(40), levels)
                target.fixedHead = 1
                assertEquals(0, player.readSpectrum(id, levels))
                target.fixedHead = 5
                assertEquals(1, player.readSpectrum(id, levels))
                assertArrayEquals(byteArrayOf(10), levels)
            } finally {
                player.close()
            }
        }

    @Test
    fun `watch replaces its predecessor and matches only its timeline`() = runTest {
        val target = FakeTarget(RATE).apply { fixedHead = 0 }
        val source = FakeSource(RATE, chunks = 3, framesPerChunk = 2)
        val occurrence = source.token.withPlayback(SourceToken.SequenceId(1), Playback.Id(1))
        val loop = occurrence.nextTimeline()
        source.sliceTokens = listOf(source.token, occurrence, loop)
        val player = createPlayer(source, target)
        val id = Player.RunId(1)
        val replaced = mutableListOf<Player.Position>()
        val matches = mutableListOf<Player.Position>()

        assertTrue(player.start(id) {})
        val old = player.watchTransition(id, occurrence, replaced::add)
        player.watchTransition(id, loop, matches::add)
        old.release()
        runCurrent()
        target.fixedHead = 3
        advanceTimeBy(10)
        runCurrent()
        val oldPosition = Player.Position(occurrence, TimeStamp.fromMilliseconds(3))
        assertEquals(oldPosition, player.readPosition(id, occurrence))
        assertNull(player.readPosition(id, loop))
        assertNull(player.readPosition(Player.RunId(2), occurrence))
        assertTrue(matches.isEmpty())

        target.fixedHead = 4
        advanceTimeBy(10)
        runCurrent()
        val loopStart = Player.Position(loop, TimeStamp.fromMilliseconds(4))
        assertEquals(listOf(loopStart), matches)
        assertTrue(replaced.isEmpty())
        val immediate = mutableListOf<Player.Position>()
        player.watchTransition(id, loop, immediate::add)
        assertEquals(listOf(loopStart), immediate)

        target.fixedHead = 6
        advanceUntilIdle()
        assertEquals(listOf(loopStart), matches)
        player.close()
    }

    @Test
    fun `a watch armed while waiting for PCM observes only until release or match`() = runTest {
        val target = FakeTarget(RATE).apply { fixedHead = 0 }
        val source = FakeSource(RATE, chunks = 3, framesPerChunk = 2).apply {
            pauseAfter = 2
            gate = CompletableDeferred()
            sliceTokens = listOf(token, token.nextTimeline())
        }
        val next = source.sliceTokens.last()
        val player = createPlayer(source, target)
        val id = Player.RunId(1)
        val matches = mutableListOf<Player.Position>()
        try {
            assertTrue(player.start(id) {})
            runCurrent()
            assertEquals(4L, target.writtenFrames)

            val cancelled = player.watchTransition(id, next, matches::add)
            runCurrent()
            val readsBeforeRelease = target.headCalls
            cancelled.release()
            target.fixedHead = 3
            advanceTimeBy(30)
            runCurrent()
            assertTrue(matches.isEmpty())
            assertEquals(readsBeforeRelease, target.headCalls)

            target.fixedHead = 0
            player.watchTransition(id, next, matches::add)
            runCurrent()
            target.fixedHead = 3
            advanceTimeBy(30)
            runCurrent()
            assertEquals(listOf(Player.Position(next, TimeStamp.fromMilliseconds(3))), matches)
            val readsAfterMatch = target.headCalls
            advanceTimeBy(30)
            runCurrent()
            assertEquals(readsAfterMatch, target.headCalls)
            assertEquals(4L, target.writtenFrames)
        } finally {
            player.close()
        }
    }

    @Test
    fun `pending watches do not publish after release stop or close`() = runTest {
        val target = FakeTarget(RATE).apply { fixedHead = 0 }
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 2)
        val next = source.token.nextTimeline()
        source.sliceTokens = listOf(source.token, next)
        val player = createPlayer(source, target)
        val id = Player.RunId(1)
        val matches = mutableListOf<Player.Position>()

        assertTrue(player.start(id) {})
        player.watchTransition(id, next, matches::add).release()
        runCurrent()
        target.fixedHead = 2
        advanceTimeBy(10)
        runCurrent()
        assertTrue(matches.isEmpty())

        target.fixedHead = 0
        player.watchTransition(id, next, matches::add)
        target.fixedHead = 2
        player.stop(id)
        advanceUntilIdle()
        assertTrue(matches.isEmpty())

        source.gate = CompletableDeferred()
        val second = Player.RunId(2)
        assertTrue(player.start(second) {})
        player.watchTransition(second, next, matches::add)
        player.close()
        assertTrue(matches.isEmpty())
    }

    @Test
    fun `padding is unmapped but settlement freezes the exact real end`() = runTest {
        val target = FakeTarget(RATE).apply { fixedHead = 0 }
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 2).apply {
            sliceEnd = TimeStamp.fromMilliseconds(3)
        }
        val player = createPlayer(source, target)
        val id = Player.RunId(1)
        val settlements = mutableListOf<Player.Settlement>()
        var paddingPosition: Player.Position? = source.position(0)
        target.onWrite = {
            if (target.writtenFrames > 2) {
                target.fixedHead = 4
                paddingPosition = player.readPosition(id, source.token)
            }
        }

        assertTrue(player.start(id, settlements::add))
        advanceUntilIdle()

        assertNull(paddingPosition)
        assertEquals(source.position(3), settlements.single().audiblePosition)
        player.close()
    }

    @Test
    fun `drain watch matches the exact real end when the head skips into padding`() = runTest {
        val target = FakeTarget(RATE).apply { fixedHead = 1 }
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 2).apply {
            sliceTokens =
                listOf(token, token.withPlayback(SourceToken.SequenceId(1), Playback.Id(1)))
            sliceEnd = TimeStamp.fromMilliseconds(5)
        }
        val final = source.sliceTokens.last()
        val player = createPlayer(source, target)
        val id = Player.RunId(1)
        val events = mutableListOf<Pair<String, Player.Position?>>()
        target.onWrite = {
            if (target.writtenFrames > 4) target.fixedHead = 6
        }

        try {
            assertTrue(player.start(id) { events += "settlement" to it.audiblePosition })
            player.watchTransition(id, final) {
                events += "match" to it
                events += "live read" to player.readPosition(id, final)
            }
            advanceUntilIdle()

            val end = Player.Position(final, TimeStamp.fromMilliseconds(5))
            assertEquals(listOf("match" to end, "live read" to null, "settlement" to end), events)
        } finally {
            player.close()
        }
    }

    @Test
    fun `unavailable head falls back to accepted samples during drain`() = runTest {
        val target = FakeTarget(RATE).apply { supportsHead = false }
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 4)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()
        val matches = mutableListOf<Player.Position>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        player.watchTransition(Player.RunId(1), source.token, matches::add)
        advanceUntilIdle()

        val settlement = settlements.single()
        assertNull(settlement.failure)
        assertEquals(TimeStamp.fromMilliseconds(8), settlement.audiblePosition?.time)
        assertEquals(listOf(source.position(4)), matches)

        player.close()
    }

    @Test
    fun `start is rejected while active and the slot is reusable after cleanup`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 2)
        val gate = CompletableDeferred<Unit>().also { source.gate = it }
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()
        assertFalse(player.start(Player.RunId(2)) { settlements += it })

        player.stop(Player.RunId(1))
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(Player.RunId(1)), settlements.map { it.runId })

        source.gate = null
        assertTrue(player.start(Player.RunId(3)) { settlements += it })
        advanceUntilIdle()
        assertEquals(listOf(Player.RunId(1), Player.RunId(3)), settlements.map { it.runId })

        player.close()
    }

    @Test
    fun `close waits for cleanup, releases once and rejects later starts`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 2)
        source.gate = CompletableDeferred()
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        val closing = async { player.close() }
        advanceUntilIdle()
        closing.await()

        assertEquals(1, settlements.size)
        assertNull(settlements.single().failure)
        assertEquals(1, target.released)
        assertFalse(player.start(Player.RunId(2)) { settlements += it })
    }

    @Test
    fun `close waits for a callback after its run slot becomes reusable`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 2)
        val player = createPlayer(source, target)
        val events = mutableListOf<String>()
        target.onRelease = { events += "release" }

        assertTrue(player.start(Player.RunId(1)) {
            // Close sees no active run yet must wait for this callback to finish.
            async(start = CoroutineStart.UNDISPATCHED) {
                player.close()
                events += "closed"
            }
            events += "delivered"
        })
        advanceUntilIdle()

        assertEquals(listOf("delivered", "release", "closed"), events)
        player.close()
        assertEquals(1, target.released)
    }

    @Test
    fun `restart during settlement delivery still settles before close releases`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 2)
        val player = createPlayer(source, target)
        val events = mutableListOf<String>()
        var restarted = false
        target.onRelease = { events += "release" }

        assertTrue(player.start(Player.RunId(1)) {
            restarted = player.start(Player.RunId(2)) { events += "second settled" }
            repeat(2) {
                async(start = CoroutineStart.UNDISPATCHED) {
                    player.close()
                    events += "closed"
                }
            }
            events += "first settled"
        })
        advanceUntilIdle()

        assertTrue(restarted)
        assertEquals(
            listOf("first settled", "second settled", "release", "closed", "closed"),
            events
        )
        assertEquals(1, target.released)
    }

    @Test
    fun `stop before the workers start still settles and frees the slot`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 2, framesPerChunk = 2)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        player.stop(Player.RunId(1))
        advanceUntilIdle()

        val settlement = settlements.single()
        assertEquals(Player.RunId(1), settlement.runId)
        assertNull(settlement.failure)
        assertEquals(0, target.started)

        assertTrue(player.start(Player.RunId(2)) { settlements += it })
        advanceUntilIdle()
        assertEquals(listOf(Player.RunId(1), Player.RunId(2)), settlements.map { it.runId })

        player.close()
    }

    @Test
    fun `close between render and writer dispatch waits for the admitted writer`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 2)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
        val renderDispatcher = object : CoroutineDispatcher() {
            private var firstDispatch = true

            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (firstDispatch) {
                    firstDispatch = false
                    async(start = CoroutineStart.UNDISPATCHED) {
                        player.close()
                        events += "closed"
                    }
                }
                dispatcher.dispatch(context, block)
            }

            lateinit var player: Player
        }
        val player = PlayerImpl(source, target, renderDispatcher, dispatcher)
        renderDispatcher.player = player
        target.onRelease = { events += "release" }

        assertTrue(player.start(Player.RunId(1)) { events += "settled" })
        advanceUntilIdle()

        assertEquals(listOf("settled", "release", "closed"), events)
        assertEquals(0, target.started)
    }

    @Test
    fun `superseded pull keeps the run alive and retries`() = runTest {
        val target = FakeTarget(RATE)
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 2)
        source.supersedeFirst = true
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        val settlement = settlements.single()
        assertNull(settlement.failure)
        assertEquals(TimeStamp.fromMilliseconds(2), settlement.audiblePosition?.time)

        player.close()
    }

    @Test
    fun `drain polls a lagging head and pads the remaining tail`() = runTest {
        val target = FakeTarget(RATE).apply { pollStepFrames = 1 }
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 4)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        val settlement = settlements.single()
        assertNull(settlement.failure)
        assertEquals(TimeStamp.fromMilliseconds(4), settlement.audiblePosition?.time)
        assertTrue(target.writeCalls >= 2)
        assertTrue(target.stopped >= 1)

        player.close()
    }

    @Test
    fun `drain pads up to a full buffer before the head can advance`() = runTest {
        val target = FakeTarget(RATE).apply {
            primeFrames = 8
            pollStepFrames = 1
        }
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 2)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        val settlement = settlements.single()
        assertNull(settlement.failure)
        assertEquals(TimeStamp.fromMilliseconds(2), settlement.audiblePosition?.time)
        assertTrue(target.writtenFrames >= 8)

        player.close()
    }

    @Test
    fun `a stalled playback head settles the drain as an output failure`() = runTest {
        val target = FakeTarget(RATE)
        val output = object : PcmTarget by target {
            override fun playbackHead() = FrameIndex(minOf(target.writtenFrames, 1L))
        }
        val source = FakeSource(RATE, chunks = 3, framesPerChunk = 4)
        val player = createPlayer(source, output)
        val settlements = mutableListOf<Player.Settlement>()

        try {
            assertTrue(player.start(Player.RunId(1)) { settlements += it })
            advanceTimeBy(3000)

            val settlement = settlements.single()
            assertEquals("Output drain stalled", settlement.failure?.message)
            assertEquals(TimeStamp.fromMilliseconds(1), settlement.audiblePosition?.time)
            assertEquals(1, target.stopped)
            assertFalse(player.start(Player.RunId(2)) { settlements += it })
        } finally {
            player.close()
        }
    }

    @Test
    fun `drain keeps waiting while the playback head advances`() = runTest {
        val target = FakeTarget(RATE, bufferSamples = 480).apply { pollStepFrames = 1 }
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 240)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        try {
            assertTrue(player.start(Player.RunId(1)) { settlements += it })
            advanceTimeBy(2100)
            assertTrue(settlements.isEmpty())
            advanceTimeBy(900)

            val settlement = settlements.single()
            assertNull(settlement.failure)
            assertEquals(TimeStamp.fromMilliseconds(240), settlement.audiblePosition?.time)
        } finally {
            player.close()
        }
    }

    @Test
    fun `head failure after full write preserves the exact slice end`() = runTest {
        val target = FakeTarget(RATE)
        var failed = false
        val output = object : PcmTarget by target {
            override fun playbackHead(): FrameIndex? {
                if (!failed && target.writtenFrames > 0) {
                    failed = true
                    throw IOException("head failed")
                }
                return target.playbackHead()
            }
        }
        val exactEnd = TimeStamp.fromMilliseconds(3)
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 2).apply { sliceEnd = exactEnd }
        val player = createPlayer(source, output)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        val settlement = settlements.single()
        assertEquals("head failed", settlement.failure?.message)
        assertEquals(exactEnd, settlement.audiblePosition?.time)
        player.close()
    }

    @Test
    fun `failed final head read settles with the last valid position`() = runTest {
        val target = FakeTarget(RATE).apply {
            primeFrames = 16
            pollStepFrames = 1
        }
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 2)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        runCurrent()
        assertTrue(settlements.isEmpty())
        assertTrue(target.writtenFrames >= 8)
        target.failHeadAfter = 0
        player.stop(Player.RunId(1))
        advanceUntilIdle()

        val settlement = settlements.single()
        assertEquals("head failed", settlement.failure?.message)
        assertEquals(TimeStamp.fromMilliseconds(0), settlement.audiblePosition?.time)
        assertTrue(target.stopped >= 1)

        player.close()
    }

    @Test
    fun `failed head read without a prior reading reports no position`() = runTest {
        val target = FakeTarget(RATE).apply {
            supportsHead = false
            failHeadAfter = 3
        }
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 2)
        val player = createPlayer(source, target)
        val settlements = mutableListOf<Player.Settlement>()

        assertTrue(player.start(Player.RunId(1)) { settlements += it })
        advanceUntilIdle()

        val settlement = settlements.single()
        assertEquals("head failed", settlement.failure?.message)
        assertNull(settlement.audiblePosition)
        assertTrue(target.stopped >= 1)

        player.close()
    }

    @Test
    fun `construction fails when the target cannot allocate buffers`() = runTest {
        val target = FakeTarget(RATE).apply { failAllocate = IOException("no buffers") }
        val source = FakeSource(RATE, chunks = 1, framesPerChunk = 2)

        val failure = assertThrows(IOException::class.java) { createPlayer(source, target) }
        assertEquals("no buffers", failure.message)
    }

    private fun TestScope.createPlayer(source: PcmSource, target: PcmTarget) = PlayerImpl(
        source,
        target,
        StandardTestDispatcher(testScheduler),
        StandardTestDispatcher(testScheduler),
    )

    private fun snapshot(end: Int, vararg levels: Byte) = SpectrumSnapshot(end, levels)

    private class FakeSource(
        override val sampleRate: Frequency,
        private val chunks: Int,
        private val framesPerChunk: Int,
        private val failAfter: Int? = null,
    ) : PcmSource {
        override val token = PcmSource.Token(0)
        var gate: CompletableDeferred<Unit>? = null
        var pauseAfter = 0
        var sliceTokens = emptyList<PcmSource.Token>()
        var spectra = emptyList<List<SpectrumSnapshot>?>()
        var supersedeFirst = false
        var pullCancellation: CancellationException? = null
        var sliceEnd: TimeStamp? = null
        private var superseded = false
        private var produced = 0
        private var producedFrames = 0L
        private var segment: CaptureSegment? = null

        override suspend fun pull(
            run: Player.RunId,
            token: PcmSource.Token,
            destination: PcmBuffer.Slice,
        ): PullResult {
            if (produced >= pauseAfter) gate?.await()
            if (supersedeFirst && !superseded) {
                superseded = true
                return PullResult.Superseded
            }
            if (failAfter != null && produced >= failAfter) {
                pullCancellation?.let { throw it }
                return PullResult.Failed(IOException("render failed"))
            }
            if (produced >= chunks) return PullResult.End
            val frames = minOf(framesPerChunk, destination.size.value / CHANNELS_COUNT)
            val start = TimeStamp.fromMilliseconds(producedFrames * 1_000 / sampleRate.value)
            val end =
                TimeStamp.fromMilliseconds((producedFrames + frames) * 1_000 / sampleRate.value)
            val pcm = PcmBuffer.Slice(
                destination.buffer,
                destination.offset,
                SamplesCount(frames * CHANNELS_COUNT),
            )
            ++produced
            repeat(pcm.size.value) { sample ->
                pcm.buffer.value[pcm.offset.value + sample] =
                    (producedFrames + sample / CHANNELS_COUNT).toShort()
            }
            producedFrames += frames
            return Slice(
                pcm,
                sliceTokens.getOrElse(produced - 1) { token },
                start,
                sliceEnd ?: end,
                spectra.getOrNull(produced - 1)?.let {
                    CapturedSpectrum(segment?.takeIf { it.run == run } ?: CaptureSegment(run)
                        .also { segment = it }, it)
                },
            )
        }

        fun position(ms: Long) = Player.Position(token, TimeStamp.fromMilliseconds(ms))
    }

    private class FakeTarget(
        override val sampleRate: Frequency,
        private val bufferSamples: Int = 16,
    ) : PcmTarget {
        override var capacityFrames = FramesCount(bufferSamples / CHANNELS_COUNT)
        var failWrite: Exception? = null
        var failAllocate: Exception? = null
        var failHeadAfter: Int? = null
        var onStop: () -> Unit = {}
        var onRelease: () -> Unit = {}
        var onWrite: () -> Unit = {}
        var acceptLimit: Int? = null
        var supportsHead = true
        var fixedHead: Long? = null
        var pollStepFrames = 0L
        var primeFrames = 0L
        var started = 0
        var stopped = 0
        var released = 0
        var writeCalls = 0
        val writtenFrames: Long get() = writtenSamples / CHANNELS_COUNT
        private var running = false
        private var writtenSamples = 0L
        private var playedFrames = 0L
        private var starvedPolls = 0
        var headCalls = 0
            private set

        override fun allocateBuffer(): PcmBuffer {
            failAllocate?.let { throw it }
            return PcmBuffer(ShortArray(bufferSamples))
        }

        override fun start() {
            ++started
            running = true
            writtenSamples = 0
            playedFrames = 0
            starvedPolls = 0
            headCalls = 0
        }

        override fun writeSamples(pcm: PcmBuffer.Slice): SamplesCount {
            failWrite?.let { throw it }
            val accepted = minOf(pcm.size.value, acceptLimit ?: pcm.size.value)
            ++writeCalls
            writtenSamples += accepted
            if (pollStepFrames == 0L) playedFrames = writtenFrames
            onWrite()
            return SamplesCount(accepted)
        }

        override fun playbackHead(): FrameIndex? {
            failHeadAfter?.let {
                if (headCalls >= it) throw IOException("head failed")
            }
            ++headCalls
            if (!supportsHead || !running) return null
            fixedHead?.let { return FrameIndex(it) }
            if (playedFrames == 0L && writtenFrames < primeFrames) {
                if (++starvedPolls < STARVE_LIMIT) return FrameIndex(playedFrames)
            }
            starvedPolls = 0
            playedFrames = if (pollStepFrames > 0) {
                minOf(writtenFrames, playedFrames + pollStepFrames)
            } else {
                writtenFrames
            }
            return FrameIndex(playedFrames)
        }

        override fun stop() {
            onStop()
            ++stopped
            running = false
        }

        override fun release() {
            onRelease()
            ++released
        }
    }

    private companion object {
        val RATE = Frequency(1_000)
        const val STARVE_LIMIT = 1_000
    }
}
