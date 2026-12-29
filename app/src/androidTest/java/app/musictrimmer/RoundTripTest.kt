package app.musictrimmer

import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer.OutputFormat
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.musictrimmer.audio.AudioDecoder
import app.musictrimmer.audio.ClipExporter
import app.musictrimmer.audio.Job
import app.musictrimmer.audio.Selection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 真的解碼、裁剪、存檔，再把存好的檔案打開，檢查長度和內容位置。 */
@RunWith(AndroidJUnit4::class)
class RoundTripTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = File(context.cacheDir, "source")

    @Test fun mp3ConstantBitRate() = trimAndCheck("cbr", TestAudio.asset("half_silence.mp3"))
    @Test fun mp3VariableBitRate() = trimAndCheck("vbr", TestAudio.asset("half_silence_vbr.mp3"))
    @Test fun mp3FromLame() = trimAndCheck("lame -V2", TestAudio.asset("half_silence_lame_v2.mp3"))

    @Test fun wavSampleRates() {
        for (rate in listOf(8_000, 11_025, 16_000, 22_050, 32_000, 37_800, 44_100, 48_000, 88_200, 96_000, 192_000)) {
            trimAndCheck("wav $rate Hz", TestAudio.wav(rate = rate))
        }
    }

    @Test fun wavBitDepths() {
        for (bits in listOf(8, 16, 24, 32)) trimAndCheck("wav $bits bit", TestAudio.wav(bits = bits))
    }

    @Test fun mono() = trimAndCheck("mono", TestAudio.wav(channels = 1))

    @Test fun compressedFormats() {
        encoded("m4a", MediaFormat.MIMETYPE_AUDIO_AAC, 44_100, 2, 128_000, OutputFormat.MUXER_OUTPUT_MPEG_4)
        encoded("flac", MediaFormat.MIMETYPE_AUDIO_FLAC, 44_100, 2, 700_000, null)
        encoded("opus", MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, 2, 96_000, OutputFormat.MUXER_OUTPUT_OGG)
        encoded("amr", MediaFormat.MIMETYPE_AUDIO_AMR_NB, 8_000, 1, 12_200, OutputFormat.MUXER_OUTPUT_3GPP)
    }

    private fun encoded(label: String, mime: String, rate: Int, channels: Int, bitRate: Int, container: Int?) {
        val canEncode = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .any { it.isEncoder && mime in it.supportedTypes }
        if (!canEncode) return // 例如 Android 10 沒有 Opus 編碼器，無法產生測試檔
        TestAudio.encode(source, mime, rate, channels, bitRate, container)
        trimAndCheck(label, source.readBytes())
    }

    private fun trimAndCheck(label: String, content: ByteArray) = try {
        source.writeBytes(content)
        val song = AudioDecoder.decode(context, Uri.fromFile(source), File(context.cacheDir, "a.pcm"), Job()) {}
        assertEquals("$label 歌曲長度", 10_000.0, song.durationMs.toDouble(), 120.0)

        val clip = ClipExporter.export(context, song, Selection(4_000, 7_000, song.durationMs), "測試/剪輯", Job()) {}
        try {
            assertTrue(clip.displayName, clip.displayName.endsWith(".m4a"))
            val saved = AudioDecoder.decode(context, clip.uri, File(context.cacheDir, "b.pcm"), Job()) {}
            // AAC 以 1024 個取樣為一格，低取樣率時頭尾最多各多出一兩格
            val tolerance = 100.0 + 2_048_000.0 / song.sampleRate
            assertEquals("$label 剪輯長度", 3_000.0, saved.durationMs.toDouble(), tolerance)
            val firstSound = saved.peaks.indexOfFirst { it > 0.5f } * 20.0
            assertEquals("$label 聲音應該在第 1 秒開始", 1_000.0, firstSound, tolerance)
        } finally {
            context.contentResolver.delete(clip.uri, null, null)
        }
        Unit
    } catch (e: Exception) {
        throw AssertionError("$label 失敗：$e", e)
    }
}
