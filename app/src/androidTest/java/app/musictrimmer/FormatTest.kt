package app.musictrimmer

import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.musictrimmer.audio.AudioDecoder
import app.musictrimmer.audio.ClipExporter
import app.musictrimmer.audio.DecodedAudio
import app.musictrimmer.audio.Fade
import app.musictrimmer.audio.Job
import app.musictrimmer.audio.SaveFormat
import app.musictrimmer.audio.SavedClip
import app.musictrimmer.audio.Selection
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

/** 每一種存檔格式都真的存檔，再用手機自己的解碼器打開來比對。 */
@RunWith(AndroidJUnit4::class)
class FormatTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = File(context.cacheDir, "format-source")

    @Test fun everyFormatSavesInTheRightPlace() {
        val song = decode(TestAudio.wav())
        for (format in SaveFormat.values()) save(song, format, name = "格式/測試") { clip ->
            val name = clip.displayName
            assertTrue(name, name.startsWith("格式 測試") && name.endsWith(".${format.extension}"))
            assertEquals("只能有一個副檔名：$name", 1, name.count { it == '.' })
            context.contentResolver.query(
                clip.uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.SIZE), null, null, null,
            )!!.use {
                it.moveToFirst()
                assertEquals("${format.folder}/${ClipExporter.FOLDER}/", it.getString(0))
                val real = context.contentResolver.openFileDescriptor(clip.uri, "r")!!.use { f -> f.statSize }
                assertTrue("$format 大小 $real", real > 10_000)
                assertEquals("$format 登記的大小", real, it.getLong(1))
            }
            val saved = reopen(clip)
            val tolerance = 100.0 + 2_048_000.0 / song.sampleRate
            assertEquals("$format 長度", 3_000.0, saved.durationMs.toDouble(), tolerance)
            assertEquals("$format 位置", 1_000.0, saved.peaks.indexOfFirst { it > 0.5f } * 20.0, tolerance)
        }
    }

    @Test fun ringtoneAppearsInPhoneSettings() = save(decode(TestAudio.wav()), SaveFormat.RINGTONE) { clip ->
        context.contentResolver.query(clip.uri, arrayOf("is_ringtone", "is_music"), null, null, null)!!.use {
            it.moveToFirst()
            assertEquals(1, it.getInt(0))
        }
    }

    @Test fun wavIsIdenticalToWhatWasHeard() {
        val song = decode(music(44_100, 2))
        save(song, SaveFormat.WAV) { clip ->
            val expected = pcm(song).copyOfRange(4 * 44_100 * 2, 7 * 44_100 * 2)
            assertArrayEquals(expected, pcm(reopen(clip)))
        }
    }

    /** 和原本的聲音對齊後相減，剩下的誤差要很小。 */
    @Test fun mp3SoundsLikeTheOriginal() {
        for (rate in listOf(8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000)) for (channels in 1..2) {
            val song = decode(music(rate, channels))
            assertEquals(rate, song.sampleRate)
            save(song, SaveFormat.MP3) { clip ->
                val saved = reopen(clip)
                assertEquals("$rate 聲道", channels, saved.channels)
                assertEquals("$rate 取樣率", rate, saved.sampleRate)
                assertEquals("$rate Hz 長度", 3_000.0, saved.durationMs.toDouble(), 200.0)
                val original = pcm(song).copyOfRange(4 * rate * channels, 7 * rate * channels)
                val (snr, lag) = compare(original, pcm(saved), channels, rate)
                Log.i("FormatTest", "MP3 $rate Hz x$channels SNR=%.1f dB lag=$lag".format(snr))
                assertTrue("$rate Hz $channels 聲道的雜訊比只有 $snr dB", snr > 20)
            }
        }
    }

    @Test fun fadesAreInTheSavedFile() {
        val song = decode(music(44_100, 2))
        for (format in SaveFormat.values()) save(song, format, Fade(atStart = true, atEnd = true)) { clip ->
            val peaks = reopen(clip).peaks
            val n = peaks.size
            assertTrue("$format 開頭 ${peaks[n / 20]}", peaks[n / 20] < 0.1f)
            assertTrue("$format 結尾 ${peaks[n - n / 20]}", peaks[n - n / 20] < 0.15f)
            assertTrue("$format 中間 ${peaks[n / 2]}", peaks[n / 2] > 0.6f)
        }
    }

    /** 選 1 秒時，變化完就要是正常音量；選 20 秒但段落只有 3 秒，也要能存。 */
    @Test fun chosenFadeLengthIsInTheSavedFile() {
        val song = decode(music(44_100, 2))
        for (format in SaveFormat.values()) save(song, format, Fade(atStart = true, atEnd = true, ms = 1_000)) { clip ->
            val peaks = reopen(clip).peaks
            val n = peaks.size
            assertTrue("$format 0.15 秒", peaks[n / 20] < 0.2f)
            assertTrue("$format 1.3 秒 ${peaks[n * 13 / 30]}", peaks[n * 13 / 30] > 0.6f)
            assertTrue("$format 1.7 秒 ${peaks[n * 17 / 30]}", peaks[n * 17 / 30] > 0.6f)
            assertTrue("$format 2.85 秒", peaks[n - n / 20] < 0.2f)
        }
        save(song, SaveFormat.M4A, Fade(atStart = true, atEnd = true, ms = Fade.MAX_MS)) { clip ->
            val peaks = reopen(clip).peaks
            assertTrue(peaks[peaks.size / 20] < 0.1f && peaks[peaks.size / 2] > 0.6f)
        }
    }

    /** 轉傳安裝檔時，授權全文也要跟著走。 */
    @Test fun licenseIsInsideTheApp() {
        val text = context.assets.open(MainActivity.LICENSE_FILE).bufferedReader().use { it.readText() }
        assertTrue(text.contains("GNU LIBRARY GENERAL PUBLIC LICENSE"))
        assertTrue(text.contains("END OF TERMS AND CONDITIONS"))
    }

    // ---- 工具 ----

    /** 高低音都有、左右不同的聲音，共 10 秒。 */
    private fun music(rate: Int, channels: Int): ByteArray {
        val wav = TestAudio.wav(rate = rate, channels = channels)
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until (wav.size - 44) / 2) {
            val t = (i / channels).toDouble() / rate
            val shift = if (i % channels == 0) 1.0 else 1.3
            var v = 0.0
            for (f in doubleArrayOf(110.0, 443.0, 1_330.0, 2_900.0)) v += sin(2 * PI * f * shift * t + f) * 0.18
            b.putShort(44 + i * 2, (v * 32_767).toInt().toShort())
        }
        return wav
    }

    private fun decode(wav: ByteArray): DecodedAudio {
        source.writeBytes(wav)
        return AudioDecoder.decode(context, Uri.fromFile(source), File(context.cacheDir, "format-a.pcm"), Job()) {}
    }

    private fun reopen(clip: SavedClip) =
        AudioDecoder.decode(context, clip.uri, File(context.cacheDir, "format-b.pcm"), Job()) {}

    private fun save(
        song: DecodedAudio, format: SaveFormat, fade: Fade = Fade(), name: String = "格式測試", check: (SavedClip) -> Unit,
    ) {
        val clip = ClipExporter.export(context, song, Selection(4_000, 7_000, song.durationMs), name, Job(), format, fade) {}
        try {
            check(clip)
        } catch (e: Throwable) {
            throw AssertionError("$format 失敗：$e", e)
        } finally {
            context.contentResolver.delete(clip.uri, null, null)
        }
    }

    private fun pcm(audio: DecodedAudio): ShortArray {
        val b = ByteBuffer.wrap(audio.file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(b.remaining()).also { b.get(it) }
    }

    /** 試各種延遲，回傳最好的雜訊比（dB）和那時的延遲。 */
    private fun compare(original: ShortArray, saved: ShortArray, channels: Int, rate: Int): Pair<Double, Int> {
        fun error(lag: Int, step: Int): Double {
            var signal = 1.0
            var noise = 1.0
            for (f in rate / 2 until rate * 2 step step) for (c in 0 until channels) {
                val a = original[f * channels + c].toDouble()
                val b = saved.getOrElse((f + lag) * channels + c) { 0 }.toDouble()
                signal += a * a
                noise += (a - b) * (a - b)
            }
            return 10 * log10(signal / noise)
        }
        val lag = (-200..2_400).maxByOrNull { error(it, 37) }!!
        return error(lag, 1) to lag
    }
}
