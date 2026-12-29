package app.musictrimmer

import android.media.MediaFormat
import android.media.MediaMuxer.OutputFormat
import android.net.Uri
import android.provider.MediaStore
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.concurrent.thread

/** 別人給的檔案不能信任：內容再奇怪，也只能「打不開」，不能閃退、卡死或寫到別的地方。 */
@RunWith(AndroidJUnit4::class)
class SecurityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = File(context.cacheDir, "hostile")
    /** 平常跑少量；要徹底測時加上 `-e rounds 300`。 */
    private val rounds = InstrumentationRegistry.getArguments().getString("rounds")?.toInt() ?: 25

    @Test fun wavHeadersThatLie() {
        val good = TestAudio.wav(2.0)
        fun lie(what: String, change: ByteBuffer.() -> Unit) =
            mustNotCrash(what, good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).change() })
        for (rate in listOf(0, 1, 7, 100, 1_000, 5_000_000, Int.MAX_VALUE, -1)) lie("取樣率 $rate") { putInt(24, rate) }
        for (channels in listOf(0, 3, 8, 255, -1)) lie("聲道 $channels") { putShort(22, channels.toShort()) }
        for (bits in listOf(0, 1, 7, 64, -1)) lie("位元 $bits") { putShort(34, bits.toShort()) }
        for (size in listOf(0, 1, Int.MAX_VALUE, -1)) lie("資料長度 $size") { putInt(40, size) }
    }

    @Test fun damagedMp3() = damage("mp3", TestAudio.asset("half_silence_lame_v2.mp3"))
    @Test fun damagedWav() = damage("wav", TestAudio.wav(3.0))

    @Test fun damagedM4a() {
        TestAudio.encode(source, MediaFormat.MIMETYPE_AUDIO_AAC, 44_100, 2, 128_000, OutputFormat.MUXER_OUTPUT_MPEG_4)
        damage("m4a", source.readBytes())
    }

    @Test fun namesCannotEscapeTheFolder() {
        source.writeBytes(TestAudio.wav(3.0))
        val song = AudioDecoder.decode(context, Uri.fromFile(source), File(context.cacheDir, "a.pcm"), Job()) {}
        val names = listOf(
            "../../Download/x", "..", "/sdcard/x", "a\u0000b", "a\nb", "%2e%2e%2fx", "';DROP TABLE audio;--",
            "\u202Egpj.exe", "字".repeat(500), "🎵".repeat(100), ".hidden", "CON",
        )
        for (name in names) {
            val clip = ClipExporter.export(context, song, Selection(0, 1_000, song.durationMs), name, Job()) {}
            try {
                context.contentResolver.query(clip.uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)!!.use {
                    it.moveToFirst()
                    assertEquals(name, "Music/${ClipExporter.FOLDER}/", it.getString(0))
                }
                assertTrue(clip.displayName, clip.displayName.endsWith(".m4a") && clip.displayName.none { it in "/\u0000\n\u202E" })
            } finally {
                context.contentResolver.delete(clip.uri, null, null)
            }
        }
    }

    /** 固定的亂數種子，失敗時可以重現。開頭是檔案結構，所以多改一點。 */
    private fun damage(label: String, good: ByteArray) = repeat(rounds) { seed ->
        val random = Random(seed.toLong())
        var bytes = good.copyOf()
        repeat(1 + random.nextInt(12)) {
            val range = if (random.nextBoolean()) minOf(512, bytes.size) else bytes.size
            bytes[random.nextInt(range)] = random.nextInt(256).toByte()
        }
        if (random.nextInt(4) == 0) bytes = bytes.copyOf(1 + random.nextInt(bytes.size))
        mustNotCrash("$label #$seed", bytes)
    }

    private fun mustNotCrash(label: String, content: ByteArray) {
        source.writeBytes(content)
        val target = File(context.cacheDir, "hostile.pcm")
        val job = Job()
        var problem: Throwable? = null
        val worker = thread {
            try {
                AudioDecoder.decode(context, Uri.fromFile(source), target, job) {}
            } catch (_: Exception) { // 打不開是正常的，畫面會說明
            } catch (e: Throwable) {
                problem = e
            }
        }
        worker.join(15_000)
        val stuck = worker.isAlive
        job.cancel()
        worker.join(5_000)
        assertTrue("$label 取消後還是停不下來", !worker.isAlive)
        problem?.let { throw AssertionError("$label 會讓 App 閃退：$it", it) }
        assertTrue("$label 卡住", !stuck)
        target.delete()
    }
}
