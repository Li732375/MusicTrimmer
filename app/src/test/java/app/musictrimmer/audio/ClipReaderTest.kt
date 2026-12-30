package app.musictrimmer.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class ClipReaderTest {
    /** 10 秒、每秒 1000 格、雙聲道，左聲道固定 20000，右聲道固定 -20000。 */
    private val audio = File.createTempFile("clip", ".pcm").let { file ->
        file.deleteOnExit()
        val b = ByteBuffer.allocate(40_000).order(ByteOrder.LITTLE_ENDIAN)
        repeat(10_000) { b.putShort(20_000).putShort(-20_000) }
        file.writeBytes(b.array())
        DecodedAudio(file, 1_000, 2, 10_000, FloatArray(0))
    }

    private fun read(fromMs: Long, toMs: Long, clip: Selection, fade: Fade, chunk: Int = 333): ShortArray {
        val out = ByteArrayOutputStream()
        ClipReader(audio, fromMs, toMs, clip, fade).use { reader ->
            val bytes = ByteArray(chunk * 4)
            while (true) {
                val n = reader.read(bytes, chunk)
                if (n == 0) break
                out.write(bytes, 0, n * 4)
            }
            assertEquals(reader.totalFrames, reader.framesRead)
        }
        return ShortArray(out.size() / 2).also { ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }

    private val clip = Selection(1_000, 9_000, 10_000)

    @Test fun withoutFadeNothingChanges() {
        val all = read(1_000, 9_000, clip, Fade())
        assertEquals(16_000, all.size)
        assertTrue(all.indices.all { all[it] == (if (it % 2 == 0) 20_000 else -20_000).toShort() })
    }

    @Test fun fadesOnlyTheChosenEnds() {
        val both = read(1_000, 9_000, clip, Fade(atStart = true, atEnd = true))
        assertEquals(0, both[0].toInt())
        assertEquals(5_000.0, both[1_500 * 2].toDouble(), 20.0) // 一半的時間，平方後是四分之一
        assertEquals(-5_000.0, both[1_500 * 2 + 1].toDouble(), 20.0)
        assertEquals(20_000, both[4_000 * 2].toInt())
        assertTrue(abs(both.last().toInt()) < 5)
        val left = both.filterIndexed { i, _ -> i % 2 == 0 }
        assertTrue("只能越來越大聲", (1..3_000).all { left[it] >= left[it - 1] })
        assertTrue("只能越來越小聲", (5_001 until 8_000).all { left[it] <= left[it - 1] })

        val start = read(1_000, 9_000, clip, Fade(atStart = true))
        assertEquals(-20_000, start.last().toInt())
        val end = read(1_000, 9_000, clip, Fade(atEnd = true))
        assertEquals(20_000, end[0].toInt())
    }

    @Test fun startingInTheMiddleSoundsTheSame() {
        val fade = Fade(atStart = true, atEnd = true)
        val all = read(1_000, 9_000, clip, fade)
        assertArrayEquals(all.copyOfRange(6_000 * 2, all.size), read(7_000, 9_000, clip, fade, chunk = 100))
    }

    @Test fun fadeLengthCanBeChosen() {
        for (ms in listOf(1_000L, 2_000L, 3_500L)) {
            val left = read(1_000, 9_000, clip, Fade(atStart = true, atEnd = true, ms = ms)).filterIndexed { i, _ -> i % 2 == 0 }
            val n = ms.toInt() // 每秒 1000 格，所以毫秒就是格數
            assertEquals("$ms 一半", 5_000.0, left[n / 2].toDouble(), 30.0)
            assertTrue("$ms 還沒到最大聲", left[n - 10] < 20_000)
            assertEquals("$ms 到最大聲", 20_000, left[n].toInt())
            assertEquals("$ms 開始變小聲前", 20_000, left[8_000 - n].toInt())
            assertTrue("$ms 開始變小聲", left[8_000 - n + 10] < 20_000)
        }
    }

    @Test fun shortClipsFadeWithoutOverlap() {
        val short = read(0, 1_000, Selection(0, 1_000, 10_000), Fade(atStart = true, atEnd = true))
        assertEquals(0, short[0].toInt())
        assertEquals("中間要到最大聲", 20_000, short[500 * 2].toInt())
        assertTrue(abs(short.last().toInt()) < 5)
    }
}
