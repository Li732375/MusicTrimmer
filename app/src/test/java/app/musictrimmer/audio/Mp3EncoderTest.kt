package app.musictrimmer.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/** 檢查 MP3 的結構；聲音對不對由裝置上的 FormatTest 實際解碼來確認。 */
class Mp3EncoderTest {
    private val rates = listOf(8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000)

    @Test fun everyRateHasUnbrokenBlocks() {
        for (rate in rates) for (channels in 1..2) for (kind in listOf("靜音", "弦波", "雜音", "爆音")) {
            val frames = rate + 123
            checkBlocks("$rate Hz $channels 聲道 $kind", encode(rate, channels, frames, sound(kind, rate, channels, frames)), rate, frames)
        }
    }

    @Test fun veryShortSounds() {
        for (frames in listOf(1, 575, 576, 1_152, 1_153)) {
            checkBlocks("$frames 格", encode(44_100, 2, frames, ByteArray(frames * 4)), 44_100, frames)
        }
    }

    private fun sound(kind: String, rate: Int, channels: Int, frames: Int): ByteArray {
        val random = Random(1)
        val bytes = ByteArray(frames * channels * 2)
        for (i in 0 until frames * channels) {
            val v = when (kind) {
                "靜音" -> 0
                "弦波" -> (sin(2 * PI * 440 * (i / channels) / rate) * 32_767).toInt()
                "雜音" -> random.nextInt(65_536) - 32_768
                else -> if (i / channels / 50 % 2 == 0) 32_767 else -32_768
            }
            bytes[i * 2] = v.toByte()
            bytes[i * 2 + 1] = (v shr 8).toByte()
        }
        return bytes
    }

    private fun encode(rate: Int, channels: Int, frames: Int, pcm: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val encoder = Mp3Encoder(out, rate, channels, frames.toLong())
        var done = 0
        while (done < frames) { // 每次給的長度不一樣，結果也要正確
            val n = minOf(1_000 + done % 7, frames - done)
            encoder.write(pcm.copyOfRange(done * channels * 2, (done + n) * channels * 2), n)
            done += n
        }
        encoder.finish()
        return out.toByteArray()
    }

    /** 從頭依檔頭寫的長度一塊一塊往後跳，必須剛好走到檔尾。 */
    private fun checkBlocks(label: String, mp3: ByteArray, rate: Int, frames: Int) {
        val bitrates1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
        val bitrates2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
        var at = 0
        var blocks = 0
        while (at < mp3.size) {
            val h = ByteBuffer.wrap(mp3, at, 4).int
            assertEquals("$label 第 $blocks 塊的開頭", 0x7FF, h ushr 21)
            val version = h ushr 19 and 3
            val kbps = (if (version == 3) bitrates1 else bitrates2)[h ushr 12 and 15]
            val size = (if (version == 3) 144_000 else 72_000) * kbps / rate + (h ushr 9 and 1)
            at += size
            blocks++
        }
        assertEquals("$label 檔尾", mp3.size, at)
        val info = String(mp3, Charsets.ISO_8859_1).indexOf("Info")
        assertTrue(label, info in 13..36)
        val fields = ByteBuffer.wrap(mp3, info + 8, 8)
        assertEquals("$label 塊數", blocks - 1, fields.int)
        assertEquals("$label 大小", mp3.size, fields.int)
        val spare = ByteBuffer.wrap(mp3, info + 116 + 21, 4).int ushr 8 // 頭尾多出的格數，各 12 位元
        val perBlock = if (rate >= 32_000) 1_152 else 576
        assertEquals("$label 長度", frames, (blocks - 1) * perBlock - (spare ushr 12) - (spare and 0xFFF))
    }
}
