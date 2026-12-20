package app.zxtune.core.jni

import app.zxtune.TimeStamp
import app.zxtune.core.ModuleAttributes
import app.zxtune.core.Player
import app.zxtune.core.Properties
import app.zxtune.core.render
import app.zxtune.use
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    fun testAnalyze() {
        underTest.analyze(ByteArray(0))
        val levels = ByteArray(7) { 100 }
        underTest.analyze(levels)
        assertArrayEquals(ByteArray(7) { 100 }, levels)
    }

    @Test
    fun testRender() {
        assertThrows(IllegalArgumentException::class.java) {
            underTest.render(ShortArray(2), 0, 2)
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
            assertEquals(0, player.render(ShortArray(0)))
            val position = player.position
            assertEquals(0, player.render(ShortArray(4), 0, 0))
            assertEquals(position, player.position)
            assertIllegalArgument { player.render(ShortArray(4), 0, 3) }
            assertIllegalArgument { player.render(ShortArray(4), 1, 2) }
            assertIllegalArgument { player.render(ShortArray(4), 0, 6) }
            assertIllegalArgument { player.render(ShortArray(4), 4, 2) }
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
    fun seekDiscardsUnreadPcm() = loadPsg(multiFramePsg()).use {
        val frameSize = stereoShortCount(20)
        val expected = ShortArray(2 * frameSize)
        createPlayer(SAMPLE_RATE).use {
            assertEquals(expected.size, render(expected))
        }
        createPlayer(SAMPLE_RATE).use {
            val prefix = ShortArray(frameSize + frameSize / 2)
            assertEquals(prefix.size, render(prefix))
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

    private fun assertIllegalArgument(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    private companion object {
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
