package app.zxtune.core.jni

import android.net.Uri
import app.zxtune.TimeStamp
import app.zxtune.core.Identifier
import app.zxtune.core.ModuleAttributes
import app.zxtune.core.Player
import app.zxtune.core.Properties
import app.zxtune.core.render
import app.zxtune.playback.FileItem
import app.zxtune.playback.ItemRef
import app.zxtune.playback.service.FileRef
import app.zxtune.playback.service.Player as OutputPlayer
import app.zxtune.playback.service.PullResult
import app.zxtune.playback.service.Queue
import app.zxtune.playback.service.QueueSource
import app.zxtune.playback.service.QueueSource.Order
import app.zxtune.playback.service.QueueSource.QueueResult
import app.zxtune.playback.service.QueueSource.Traversal
import app.zxtune.playback.service.Session
import app.zxtune.playback.service.Slice
import app.zxtune.sound.Frequency
import app.zxtune.sound.PcmBuffer
import app.zxtune.sound.SampleOffset
import app.zxtune.use
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private val BEGINNING = TimeStamp.fromMilliseconds(0)
private const val SAMPLE_RATE = 44100

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class JniPlayerWrongHandleTest {

    private val underTest = JniPlayer(-1)

    init {
        JniApi.loadLibraryForTest()
    }

    @Test
    fun testSetStringProperty() {
        underTest.setProperty("property", "value")
        assertEquals("default", underTest.getProperty("property", "default"))
    }

    @Test
    fun testSetLongProperty() {
        underTest.setProperty("property", 1L)
        assertEquals(-1L, underTest.getProperty("property", -1L))
    }

    @Test
    fun testSetPosition() {
        underTest.position = BEGINNING
    }

    @Test
    fun testGetPosition() {
        assertEquals(BEGINNING, underTest.position)
    }

    @Test
    fun testGetPerformance() {
        assertEquals(0L, underTest.performance.toLong())
    }

    @Test
    fun testGetProgress() {
        assertEquals(0L, underTest.progress.toLong())
    }

    @Test
    fun testRender() {
        assertThrows(IllegalArgumentException::class.java) {
            underTest.render(ShortArray(2), 0, 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            underTest.analyze(ByteArray(1))
        }
    }

    @Test
    fun testRelease() = underTest.release()
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class JniPlayerRenderTest {

    private lateinit var api: JniApi

    @Before
    fun setUp() {
        api = JniApi()
    }

    @Test
    fun rangeAndAlignmentValidation() = loadPsg(multiFramePsg()).use {
        val module = this
        module.createPlayer(SAMPLE_RATE).use {
            val player = this
            val position = player.position
            assertEquals(stereoShortCount(20), player.render(ShortArray(0), 0, 0))
            assertEquals(stereoShortCount(20), player.render(ShortArray(4), 0, 0))
            assertEquals(position, player.position)
            assertIllegalArgument { player.render(ShortArray(4), 0, 3) }
            assertIllegalArgument { player.render(ShortArray(4), 1, 2) }
            assertIllegalArgument { player.render(ShortArray(4), 0, 6) }
            assertIllegalArgument { player.render(ShortArray(4), 4, 2) }
        }
    }

    @Test
    fun renderSpectrumKeepsFramePhaseAndLevelsAcrossPartitions() {
        for (rate in listOf(44100, 48000, 44117)) {
            val large = renderSpectrum(rate, listOf(12000))
            val small = renderSpectrum(rate, listOf(119))
            val irregular = renderSpectrum(rate, listOf(1, 2048, 722, 131, 4223), blockSize = 1000)
            assertTrue(large.ends.size < small.ends.size)
            for (other in listOf(large, irregular)) {
                assertArrayEquals(small.pcm, other.pcm)
                other.ends.zip(other.levels).forEach { (end, levels) ->
                    assertArrayEquals(small.levels[small.ends.indexOf(end)], levels)
                }
            }
            assertEquals(
                (0..6).map { 2048 + (it * rate + 24) / 25 }.filter { it <= large.pcm.size / 2 },
                small.ends,
            )
            val low = small.levels.first()
            val high = small.levels[3]
            assertTrue(low.indexOf(low.max()) < 16)
            assertTrue(high.indexOf(high.max()) > 32)
            assertTrue(low.max() > 80 && high.max() > 80)
            assertArrayEquals(ByteArray(48), small.levels.last())
        }
    }

    @Test
    fun renderSpectrumKeepsOverlapAndExcludesFramesBetweenWindows() {
        fun capture(rate: Int, toneFrames: IntRange): Captured {
            val fixture = spectrumFlac(rate, 6000, blocks = 2) { frame ->
                if (frame in toneFrames) tone(frame, 8) else 0
            }
            return loadModule(fixture).use {
                createPlayer(rate).use { recordSpectrum(rate, listOf(119)) }
            }
        }

        val overlap = capture(25600, 1024 until 2048)
        assertEquals(listOf(2048, 3072, 4096), overlap.ends.take(3))
        assertTrue(overlap.levels[1].max() > 75)
        assertArrayEquals(ByteArray(48), overlap.levels[2])

        val gap = capture(96000, 2048 until 3840)
        assertTrue(gap.pcm.any { it != 0.toShort() })
        assertEquals(listOf(2048, 5888, 9728), gap.ends)
        gap.levels.forEach { assertArrayEquals(ByteArray(48), it) }
    }

    @Test
    fun analyzeValidatesWholeDestinationAndAllowsRetry() = loadModule(
        spectrumFlac(SAMPLE_RATE, 2048) { tone(it, 8) },
    ).use {
        assertEquals("FLAC", getProperty(ModuleAttributes.TYPE, ""))
        createPlayer(SAMPLE_RATE).use {
            val pcm = ShortArray(16000) { -1 }
            val levels = ByteArray(96) { -1 }
            assertEquals(0, analyze(levels))
            assertEquals(4096, render(pcm, 2, pcm.size - 2))
            assertIllegalArgument { analyze(ByteArray(97)) }
            assertIllegalArgument { analyze(ByteArray(0)) }
            assertTrue(levels.all { it == (-1).toByte() })
            assertEquals(levels.size, analyze(levels))
            assertTrue(levels.all { it in 0..100 })
            assertTrue(levels.any { it > 80 })
            assertTrue(pcm.take(2).all { it == (-1).toShort() })
            assertTrue(pcm.drop(4098).all { it == (-1).toShort() })
            assertEquals(0, analyze(levels))
            assertEquals(0, render(pcm, 2, 4096))
            assertEquals(0, analyze(levels))
        }
    }

    @Test
    fun spectrumAndPlainRenderReturnTheSameKnownPcmAtChunkBoundary() = loadModule(
        spectrumFlac(SAMPLE_RATE, 2048, blocks = 2) { tone(it, 8) },
    ).use {
        val expected = ShortArray(4102) { idx ->
            if (idx in 2 until 4098) tone((idx - 2) / 2, 8) else -1
        }
        for (capture in listOf(false, true)) {
            createPlayer(SAMPLE_RATE).use {
                val pcm = ShortArray(expected.size) { -1 }
                val count = render(pcm, 2, 4100)
                assertEquals(4096, count)
                if (capture) assertEquals(1, analyze(ByteArray(1)))
                assertArrayEquals(expected, pcm)
            }
        }
    }

    @Test
    fun primingAndSeekInvalidateAnUnanalyzedBatch() = loadModule(
        spectrumFlac(SAMPLE_RATE, 2048, blocks = 2) { tone(it, 8) },
    ).use {
        createPlayer(SAMPLE_RATE).use {
            val pcm = ShortArray(4096)
            val levels = ByteArray(1) { -1 }
            assertEquals(pcm.size, render(pcm, 0, pcm.size))
            assertEquals(pcm.size, render(pcm, 0, 0))
            assertEquals(0, analyze(levels))
            assertEquals(pcm.size, render(pcm, 0, pcm.size))
            position = BEGINNING
            assertEquals(0, analyze(levels))
            assertTrue(levels.all { it == (-1).toByte() })
        }
    }

    @Test
    fun renderSpectrumRestartsOnLoopSeekAndGap() = loadModule(
        spectrumFlac(SAMPLE_RATE, 4096) { tone(it, 8) },
    ).use {
        createPlayer(SAMPLE_RATE).use {
            setProperty(Properties.Sound.LOOPED, 1L)
            val pcm = ShortArray(8192)
            fun capture(frames: Int, count: Int, bands: Int = 1): ByteArray {
                val levels = ByteArray(bands)
                assertEquals(frames * 2, render(pcm, 0, frames * 2))
                assertEquals(count * bands, analyze(levels))
                return levels
            }
            fun prime() = assertTrue(render(ShortArray(0), 0, 0) > 0)

            prime()
            capture(2047, 0)
            assertEquals(0, analyze(ByteArray(1)))
            prime()
            assertTrue(capture(1, 1, bands = 48).any { it > 80 })
            capture(2048, 1)
            assertEquals(0L, renderedLoop)

            prime()
            assertEquals(0L, renderedLoop)
            capture(2047, 0)
            assertEquals(1L, renderedLoop)
            assertTrue(capture(1, 1)[0] > 80)

            position = BEGINNING
            capture(2047, 0)
            assertEquals(2, render(pcm, 0, 2))
            capture(2047, 0)
            assertTrue(capture(1, 1)[0] > 80)
        }
    }

    @Test
    fun regularWavProducesPcmAgainAfterSessionReplayAndSeek() = runBlocking {
        val ref = FileRef(Identifier(Uri.parse("file:///replay.wav")))
        val queue = Queue(noTracks = "No tracks found") { uri ->
            object : QueueSource {
                override fun initial(): Traversal {
                    var offered = false
                    return Traversal {
                        if (offered) return@Traversal QueueResult.End
                        offered = true
                        QueueResult.Candidate(FileRef(Identifier(uri)))
                    }
                }

                override suspend fun captureOrder(anchor: ItemRef) =
                    Order { _, _ -> Traversal { QueueResult.End } }

                override fun release() = Unit
            }
        }
        val session = Session(
            Frequency(SAMPLE_RATE),
            this,
            { true },
            { _, _ -> },
            openItem = { Result.success(FileItem(it.dataId, loadModule(wav()))) },
        )
        val source = session.pcmSource
        val run = OutputPlayer.RunId(1)
        val buffer = PcmBuffer(ShortArray(1024))
        val target = PcmBuffer.Slice(buffer, SampleOffset(0), buffer.size)
        try {
            session.open(queue, ref.id).getOrThrow()
            assertTrue(source.pull(run, source.token, target) is Slice)
            assertEquals(PullResult.End, source.pull(run, source.token, target))
            assertTrue(session.replay())
            assertTrue(source.pull(run, source.token, target) is Slice)
            assertEquals(PullResult.End, source.pull(run, source.token, target))
            val landing = checkNotNull(session.seek(source.token, TimeStamp.fromMilliseconds(3)))
            assertTrue(landing.toMilliseconds() > 0)
            assertEquals(landing, session.playbackSnapshot.position)
            assertTrue(source.pull(run, source.token, target) is Slice)
        } finally {
            session.close()
        }
    }

    @Test
    fun sampledWavReplaysAfterSeekingToZeroAtEof() = loadModule(wav()).use {
        createPlayer(SAMPLE_RATE).use {
            val initial = ShortArray(512)
            assertEquals(initial.size, render(initial))
            assertTrue(initial.any { it != 0.toShort() })
            assertEquals(0, render(ShortArray(2)))

            position = BEGINNING
            assertEquals(0L, renderedLoop)
            val replay = ShortArray(initial.size)
            assertEquals(initial.size, render(replay))
            assertArrayEquals(initial, replay)
        }
    }

    @Test
    fun deliversPcmAndPreservesOutsideRange() = loadPsg(multiFramePsg()).use {
        val module = this
        module.createPlayer(SAMPLE_RATE).use {
            val player = this
            val offset = 2
            val size = 400
            val sentinel: Short = -21846
            val buffer = ShortArray(size + 2 * offset) { sentinel }
            val rendered = player.render(buffer, offset, size)
            assertTrue(rendered > 0)
            assertTrue(rendered <= size)
            assertEquals(0, rendered % 2)
            assertEquals(sentinel, buffer[0])
            assertEquals(sentinel, buffer[offset - 1])
            assertTrue((offset until offset + rendered).any { buffer[it] != sentinel })
            for (idx in offset + rendered until buffer.size) {
                assertEquals(sentinel, buffer[idx])
            }
        }
    }

    @Test
    fun shortReadThenEofAndReplay() = loadPsg(multiFramePsg()).use {
        val module = this
        val totalShorts = stereoShortCount(duration.toMilliseconds())
        module.createPlayer(SAMPLE_RATE).use {
            val player = this
            val prefix = ShortArray(1024)
            assertEquals(prefix.size, player.render(prefix))
            val remaining = totalShorts - prefix.size
            val sentinel: Short = -21846
            val buffer = ShortArray(totalShorts) { sentinel }
            assertEquals(remaining, player.render(buffer))
            assertTrue((remaining until buffer.size).all { buffer[it] == sentinel })
            val atEnd = player.position
            val renderedLoop = player.renderedLoop
            assertEquals(0, player.render(buffer))
            assertEquals(atEnd, player.position)
            assertEquals(renderedLoop, player.renderedLoop)

            player.position = BEGINNING
            assertEquals(BEGINNING, player.position)
            val replay = ShortArray(prefix.size)
            assertEquals(replay.size, player.render(replay))
            assertArrayEquals(prefix, replay)
        }
    }

    @Test
    fun zeroSizeRenderStagesFirstPcmWithoutAdvancing() = loadPsg(multiFramePsg()).use {
        val expected = ShortArray(stereoShortCount(40))
        createPlayer(SAMPLE_RATE).use {
            assertEquals(expected.size, render(expected))
        }
        createPlayer(SAMPLE_RATE).use {
            val start = position
            val loop = renderedLoop
            assertEquals(stereoShortCount(20), render(ShortArray(0), 0, 0))
            assertEquals(stereoShortCount(20), render(ShortArray(0), 0, 0))
            assertEquals(BEGINNING, position)
            assertEquals(start, position)
            assertEquals(loop, renderedLoop)
            assertEquals(0, progress)
            val actual = ShortArray(expected.size)
            val primed = render(actual, 0, actual.size)
            assertEquals(stereoShortCount(20), primed)
            assertEquals(actual.size - primed, render(actual, primed, actual.size - primed))
            assertArrayEquals(expected, actual)
            while (render(actual) > 0) {
                // Drain to natural end.
            }
            assertEquals(0, render(ShortArray(0), 0, 0))
        }
    }

    @Test
    fun seekDiscardsUnreadPcm() = loadPsg(multiFramePsg()).use {
        val frameSize = stereoShortCount(20)
        val expected = ShortArray(2 * frameSize)
        createPlayer(SAMPLE_RATE).use {
            assertEquals(expected.size, render(expected))
        }
        createPlayer(SAMPLE_RATE).use {
            val prefix = ShortArray(frameSize + frameSize / 2)
            assertEquals(prefix.size, render(prefix))
            assertTrue(render(ShortArray(0), 0, 0) > 0)
            position = BEGINNING
            val replay = ShortArray(expected.size)
            assertEquals(frameSize, render(replay, 0, frameSize))
            assertEquals(BEGINNING, position)
            assertEquals(
                expected.size - frameSize,
                render(replay, frameSize, expected.size - frameSize)
            )
            assertArrayEquals(expected, replay)
        }
    }

    @Test
    fun partialPullsKeepFramePosition() = loadPsg(multiFramePsg()).use {
        createPlayer(SAMPLE_RATE).use {
            val pull = ShortArray(stereoShortCount(10) / 21)
            repeat(21) {
                assertEquals(pull.size, render(pull))
            }
            assertEquals(BEGINNING, position)
            assertEquals(0L, renderedLoop)
        }
    }

    @Test
    fun equalPositionWrapsCarryDifferentLoopMarkers() = loadPsg(oneFramePsg()).use {
        val loopSize = stereoShortCount(duration.toMilliseconds())
        val loopCount = 3
        val split = ShortArray((loopCount + 1) * loopSize)
        createPlayer(SAMPLE_RATE).use {
            setProperty(Properties.Sound.LOOPED, 1L)
            repeat(loopCount) { loop ->
                assertEquals(
                    loopSize,
                    render(split, loop * loopSize, 2 * loopSize)
                )
                assertEquals(BEGINNING, position)
                assertEquals(loop.toLong(), renderedLoop)
            }
        }
        createPlayer(SAMPLE_RATE).use {
            setProperty(Properties.Sound.LOOPED, 1L)
            val continuous = ShortArray(loopCount * loopSize)
            assertEquals(continuous.size, render(continuous))
            assertEquals(BEGINNING, position)
            assertEquals((loopCount - 1).toLong(), renderedLoop)
            assertArrayEquals(continuous, split.copyOf(continuous.size))
        }
    }

    @Test
    fun xmpBackedNoModuleSeekReadbackAndReplay() = loadModule(noModule()).use {
        assertEquals("Liquid Tracker", getProperty(ModuleAttributes.PROGRAM, ""))
        val secondOrderStart = duration.toMilliseconds() / 2
        createPlayer(SAMPLE_RATE).use {
            val player = this
            assertEquals(BEGINNING, player.position)
            val firstLanding = seekAndRender(player, secondOrderStart + 1000)
            assertEquals(secondOrderStart, firstLanding)
            // libxmp seeks to the start of an order, even when already in that order.
            assertEquals(firstLanding, seekAndRender(player, secondOrderStart + 200))

            val buffer = ShortArray(512)
            while (player.render(buffer) > 0) {
                // drain to natural end
            }
            val atEnd = player.position
            assertEquals(0, player.render(buffer))
            assertEquals(atEnd, player.position)

            player.position = BEGINNING
            assertEquals(BEGINNING, player.position)
            assertEquals(buffer.size, player.render(buffer))
            assertTrue(buffer.any { it != 0.toShort() })
            loadModule(noModule()).use {
                createPlayer(SAMPLE_RATE).use {
                    val fresh = ShortArray(buffer.size)
                    assertEquals(fresh.size, render(fresh))
                    assertArrayEquals(fresh, buffer)
                }
            }
        }
    }

    private fun seekAndRender(player: Player, target: Long): Long {
        player.position = TimeStamp.fromMilliseconds(target)
        val landing = player.position
        assertTrue(landing.toMilliseconds() > 0)
        val buffer = ShortArray(2)
        assertEquals(2, player.render(buffer))
        assertEquals(landing, player.position)
        return landing.toMilliseconds()
    }

    private fun loadPsg(data: ByteBuffer) = loadModule(data)

    private fun loadModule(data: ByteBuffer) = api.loadModule(data, "")

    private class Captured(val pcm: ShortArray, val ends: List<Int>, val levels: List<ByteArray>)

    private fun renderSpectrum(rate: Int, requests: List<Int>, blockSize: Int = 4000): Captured {
        val fixture = spectrumFlac(rate, blockSize, blocks = 12000 / blockSize) { frame ->
            when (frame) {
                in 0 until 4096 -> tone(frame, 8)
                in 4096 until 8192 -> tone(frame, 256)
                else -> 0
            }
        }
        return loadModule(fixture).use { createPlayer(rate).use { recordSpectrum(rate, requests) } }
    }

    private fun Player.recordSpectrum(rate: Int, requests: List<Int>): Captured {
        val bands = 48
        val pcm = ShortArray(requests.max() * 2)
        val levels = ByteArray(bands)
        val allPcm = ShortArray(24000)
        val allEnds = ArrayList<Int>()
        val allLevels = ArrayList<ByteArray>()
        var written = 0
        var request = 0
        var window = 0
        fun windowEnd(index: Int) = 2048 + (index * rate + 24) / 25
        while (true) {
            val size = requests[request++ % requests.size] * 2
            val samples = render(pcm, 0, size)
            if (samples == 0) break
            val first = window
            while (windowEnd(window) <= (written + samples) / 2) ++window
            val hasSnapshot = window != first
            assertEquals(if (hasSnapshot) bands else 0, analyze(levels))
            if (hasSnapshot) {
                allEnds += windowEnd(window - 1)
                allLevels += levels.copyOf()
            }
            pcm.copyInto(allPcm, written, endIndex = samples)
            written += samples
        }
        assertEquals(allPcm.size, written)
        return Captured(allPcm, allEnds, allLevels)
    }

    private fun assertIllegalArgument(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    private companion object {
        private fun tone(frame: Int, bin: Int) =
            (26000 * sin(2 * PI * frame * bin / 2048)).toInt().toShort()

        // Verbatim FLAC blocks let the fixture control how many frames a decoder chunk returns.
        private fun spectrumFlac(
            rate: Int,
            blockSize: Int,
            blocks: Int = 1,
            sample: (Int) -> Short,
        ): ByteBuffer {
            val frameSize = 11 + blockSize * Short.SIZE_BYTES
            return ByteBuffer.allocateDirect(46 + blocks * frameSize).apply {
                put("fLaC".toByteArray()).putInt(34) // STREAMINFO, followed by a padding block.
                putShort(blockSize.toShort()).putShort(blockSize.toShort())
                put(ByteArray(6)) // Frame size not advertised.
                putLong((rate.toLong() shl 44) or (15L shl 36) or (blocks * blockSize).toLong())
                put(ByteArray(16)) // No MD5.
                putInt(0x81000000.toInt())
                repeat(blocks) { block ->
                    val start = position()
                    putInt(0xfff87008.toInt()).put(block.toByte())
                    putShort((blockSize - 1).toShort())
                    put(crc(start, 8, 7).toByte())
                    put(2) // Verbatim subframe.
                    repeat(blockSize) { putShort(sample(block * blockSize + it)) }
                    putShort(crc(start, 16, 0x8005).toShort())
                }
                rewind()
            }
        }

        private fun ByteBuffer.crc(from: Int, bits: Int, polynomial: Int): Int {
            val highestBit = 1 shl (bits - 1)
            var crc = 0
            for (idx in from until position()) {
                crc = crc xor ((get(idx).toInt() and 255) shl (bits - 8))
                repeat(8) {
                    val carry = if (crc and highestBit != 0) polynomial else 0
                    crc = (crc shl 1) xor carry
                }
            }
            return crc
        }

        private fun wav(): ByteBuffer {
            val samples = 256
            val dataSize = samples * Short.SIZE_BYTES
            return ByteBuffer.allocateDirect(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVE".toByteArray())
                put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
                putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(dataSize)
                repeat(samples) { putShort((it * 64).toShort()) }
                rewind()
            }
        }

        private fun stereoShortCount(milliseconds: Long) =
            (milliseconds * SAMPLE_RATE / 1000).toInt() * 2

        private fun header(out: ByteArrayOutputStream) {
            out.write(byteArrayOf('P'.code.toByte(), 'S'.code.toByte(), 'G'.code.toByte(), 0x1a))
            out.write(byteArrayOf(0, 0))
            out.write(ByteArray(10))
        }

        private fun ayFrame(toneLow: Int, toneHigh: Int, volume: Int) = byteArrayOf(
            0,
            toneLow.toByte(),
            1,
            toneHigh.toByte(),
            7,
            0x3e.toByte(),
            8,
            volume.toByte(),
        )

        private fun psg(frames: List<ByteArray>): ByteBuffer {
            val out = ByteArrayOutputStream()
            header(out)
            for (frame in frames) {
                out.write(0xff)
                out.write(frame)
            }
            out.write(0xfd)
            return out.toByteArray().toDirectBuffer()
        }

        private fun multiFramePsg() = psg(
            listOf(
                ayFrame(0x00, 0x01, 0x0f),
                ayFrame(0x34, 0x02, 0x0c),
                ayFrame(0x78, 0x03, 0x09),
                ayFrame(0xbc, 0x04, 0x06),
            )
        )

        private fun oneFramePsg() = psg(listOf(ayFrame(0x00, 0x01, 0x0f)))

        private fun noModule(): ByteBuffer {
            val out = ByteArrayOutputStream()
            fun u8(v: Int) = out.write(v and 0xff)
            fun u16(v: Int) {
                u8(v)
                u8(v ushr 8)
            }
            fun u32(v: Int) {
                u16(v)
                u16(v ushr 16)
            }
            out.write(byteArrayOf('N'.code.toByte(), 'O'.code.toByte(), 0, 0))
            val name = "no".toByteArray()
            u8(name.size)
            out.write(name)
            repeat(4) { u16(0) }
            u8(0)
            u8(2) // patterns
            u8(0)
            u8(1) // channels
            u8(0)
            u16(0)
            u16(0)
            u8(0)
            // two orders terminated by 0xff, padded to 256 bytes
            u8(0)
            u8(1)
            u8(0xff)
            repeat(253) { u8(0) }
            // 63 instruments
            for (idx in 0 until 63) {
                if (idx == 0) {
                    val instName = "s".toByteArray()
                    u8(instName.size)
                    out.write(instName)
                } else {
                    u8(0)
                }
                u32(0)
                u32(0)
                u8(64) // volume
                u16(8287) // c2spd
                if (idx == 0) {
                    u16(64) // length
                    u16(0) // loop start
                    u16(64) // loop end
                } else {
                    u16(0)
                    u16(0)
                    u16(0)
                }
                u32(0)
                u16(0)
            }
            // 2 patterns x 64 rows x 1 channel
            val empty = 0x00ffffff
            for (pattern in 0 until 2) {
                for (row in 0 until 64) {
                    val note = if (row == 0) (if (pattern == 0) 12 else 24) else null
                    u32(if (note == null) empty else noteEvent(note))
                }
            }
            // sample data for instrument 0 (64 unsigned bytes)
            for (idx in 0 until 64) {
                u8(if ((idx / 8) % 2 == 0) 0xc0 else 0x40)
            }
            return out.toByteArray().toDirectBuffer()
        }

        private fun noteEvent(note: Int): Int = (note and 0x3f) or (0x7f shl 13) or (0x0f shl 20)

        private fun ByteArray.toDirectBuffer() = ByteBuffer.allocateDirect(size).apply {
            put(this@toDirectBuffer)
            position(0)
        }
    }
}
