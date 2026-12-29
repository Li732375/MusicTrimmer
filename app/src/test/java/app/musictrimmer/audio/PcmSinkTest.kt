package app.musictrimmer.audio

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class PcmSinkTest {
    private fun run(rate: Int, channels: Int, vararg samples: Int): Pair<PcmSink, List<Int>> {
        val out = ByteArrayOutputStream()
        val sink = PcmSink(out, rate, channels)
        val data = ShortArray(samples.size) { samples[it].toShort() }
        sink.write(data, data.size)
        val b = out.toByteArray()
        return sink to (b.indices step 2).map { (b[it].toInt() and 0xFF) or (b[it + 1].toInt() shl 8) }
    }

    @Test fun stereoPassesThrough() {
        val (sink, out) = run(44_100, 2, 1, -2, 32767, -32768)
        assertEquals(listOf(1, -2, 32767, -32768), out)
        assertEquals(2, sink.frames)
        assertEquals(44_100, sink.sampleRate)
    }

    @Test fun hiResIsReducedToSupportedRate() {
        val (sink, out) = run(96_000, 1, 100, 200, 300, 500)
        assertEquals(listOf(150, 400), out)
        assertEquals(48_000, sink.sampleRate)
        assertEquals(44_100, PcmSink(ByteArrayOutputStream(), 88_200, 2).sampleRate)
    }

    @Test fun unusualRateIsConvertedWithoutChangingLength() {
        val sink = PcmSink(ByteArrayOutputStream(), 37_800, 2)
        repeat(100) { sink.write(ShortArray(756), 756) } // 共 1 秒，分段寫入
        assertEquals(44_100, sink.sampleRate)
        assertEquals(44_100.0, sink.frames.toDouble(), 2.0)
    }

    @Test fun surroundBecomesStereo() {
        val (sink, out) = run(48_000, 6, 1700, 0, 0, 0, 0, 0)
        assertEquals(2, sink.channels)
        assertEquals(2, out.size)
        assertEquals(1000.0, out[0].toDouble(), 1.0)
    }

    @Test fun peaksAreNormalised() {
        val sink = PcmSink(ByteArrayOutputStream(), 8_000, 1) // 每 160 個取樣一個值
        sink.write(ShortArray(320) { if (it < 160) 500 else -1000 }, 320)
        assertEquals(listOf(0.5f, 1f), sink.finishPeaks().toList())
    }
}
