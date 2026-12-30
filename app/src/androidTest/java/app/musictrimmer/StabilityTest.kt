package app.musictrimmer

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.musictrimmer.audio.ClipExporter
import app.musictrimmer.audio.Fade
import app.musictrimmer.audio.SaveFormat
import app.musictrimmer.audio.Selection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 模擬使用者亂按、反覆取消、開到壞檔案，App 都要能繼續用，也不能留下垃圾檔案。 */
@RunWith(AndroidJUnit4::class)
class StabilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    // Android 15 起，只有畫面在前景的 App 才能播放
    private val activity = instrumentation.startActivitySync(
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
    private val trimmer = onMain { Trimmer(context) }
    private val filesBefore = savedFiles()

    @After fun cleanUp() {
        val saved = onMain { trimmer.state.saved }
        onMain { trimmer.close(); activity.finish() }
        if (saved != null) ClipExporter.delete(context, saved) // 測試裡可能已經刪掉了
    }

    @Test fun cancellingLoadAgainAndAgain() {
        val song = file(TestAudio.wav(30.0))
        repeat(20) { i ->
            onMain { trimmer.open(song) }
            Thread.sleep(i * 7L)
            onMain { trimmer.goHome() }
        }
        Thread.sleep(700)
        assertEquals(Screen.HOME, trimmer.state.screen)
        assertNull(trimmer.state.error)
        assertEquals(0, tempFiles())
    }

    @Test fun reopeningWhileLoadingKeepsOnlyTheLastSong() {
        val song = file(TestAudio.wav(10.0))
        onMain { repeat(10) { trimmer.open(song, "第 $it 首") } }
        waitFor { it.screen == Screen.EDIT }
        Thread.sleep(700)
        assertEquals("第 9 首", trimmer.state.songName)
        assertEquals(1, tempFiles())
    }

    @Test fun tappingSaveTwiceSavesOnce() {
        load()
        onMain { trimmer.save("連按"); trimmer.save("連按") }
        waitFor { it.screen == Screen.DONE }
        Thread.sleep(500)
        assertEquals(1, savedFiles() - filesBefore)
    }

    @Test fun cancellingSaveLeavesNothingBehind() {
        load(60.0)
        repeat(8) { i ->
            onMain { trimmer.save("取消") }
            Thread.sleep(i * 15L)
            onMain { trimmer.backToEdit() }
        }
        Thread.sleep(1_000)
        assertEquals(Screen.EDIT, trimmer.state.screen)
        assertNull(trimmer.state.error)
        assertEquals(0, savedFiles() - filesBefore)
        onMain { trimmer.save("取消後再存") }
        waitFor { it.screen == Screen.DONE }
    }

    @Test fun cancellingEveryFormatLeavesNothingBehind() {
        load(60.0)
        for (format in SaveFormat.values()) for (wait in listOf(0L, 5L, 10L, 15L, 20L, 25L, 30L, 60L)) {
            onMain { trimmer.setFormat(format); trimmer.save("取消") }
            Thread.sleep(wait)
            onMain {
                // 短短幾十毫秒就存完的話，是真的存好了，不算取消
                trimmer.state.saved?.let { if (trimmer.state.screen == Screen.DONE) ClipExporter.delete(context, it) }
                trimmer.backToEdit()
            }
        }
        Thread.sleep(1_000)
        assertNull(trimmer.state.error)
        assertEquals(0, savedFiles() - filesBefore)
    }

    @Test fun fadeButtons() {
        load()
        onMain {
            repeat(31) { trimmer.toggleFadeIn(); trimmer.toggleFadeOut(); trimmer.nudgeStart(1) }
            assertTrue(trimmer.state.fade.atStart && trimmer.state.fade.atEnd)
            for (ms in listOf(2_000L, 5_000L, 7_000L, 0L, 99_000L)) {
                trimmer.setFadeLength(ms)
                assertEquals(ms.coerceIn(Fade.MIN_MS, Fade.MAX_MS), trimmer.state.fade.ms)
            }
            trimmer.toggleFadeIn()
            trimmer.toggleFadeIn()
            assertEquals("關掉再打開，秒數不變", Fade.MAX_MS, trimmer.state.fade.ms)
            while (trimmer.canUndo) trimmer.undo()
            assertTrue("淡入淡出還在，離開前要提醒", trimmer.state.unsaved)
            trimmer.playClip()
        }
        Thread.sleep(500)
        assertNull(trimmer.state.error)
        // 換一首歌，要回到原本的樣子
        load()
        assertTrue(trimmer.state.fade == Fade() && trimmer.state.format == SaveFormat.M4A)
    }

    @Test fun rapidTapsAndUndo() {
        load()
        val original = trimmer.state.selection
        onMain {
            repeat(40) { i ->
                trimmer.nudgeStart(1)
                trimmer.nudgeEnd(-1)
                if (i % 3 == 0) trimmer.playClip()
                if (i % 5 == 0) trimmer.playSongFrom(i * 100L)
                if (i % 7 == 0) trimmer.startHere()
                if (i % 11 == 0) trimmer.endHere()
                trimmer.state.selection.let { assertTrue(it.lengthMs >= Selection.MIN_MS && it.endMs <= it.totalMs) }
            }
            while (trimmer.canUndo) trimmer.undo()
        }
        assertEquals(original, trimmer.state.selection)
        assertNull(trimmer.state.error)
        assertTrue(!trimmer.state.playing)
    }

    @Test fun startingAndStoppingPlaybackQuickly() {
        load()
        repeat(60) { i ->
            onMain { trimmer.playSongFrom(i * 100L) }
            Thread.sleep(i % 4 * 10L)
            if (i % 2 == 0) onMain { trimmer.stop() }
        }
        onMain { trimmer.stop() }
        Thread.sleep(300)
        assertNull(trimmer.state.error)
        assertTrue(!trimmer.state.playing)
    }

    @Test fun playbackStopsByItselfAtTheEnd() {
        load()
        onMain { trimmer.playSongFrom(9_000) }
        waitFor { !it.playing }
        assertTrue("停在 ${trimmer.state.positionMs}", trimmer.state.positionMs > 9_900)
    }

    @Test fun badFilesShowMessageAndAppStillWorks() {
        val mp3 = TestAudio.asset("half_silence.mp3")
        val bad = listOf(ByteArray(0), "這不是音樂".toByteArray(), ByteArray(50_000) { (it * 31).toByte() }, TestAudio.wav(0.5))
        for (content in bad) {
            onMain { trimmer.open(file(content)) }
            waitFor { it.screen != Screen.LOADING }
            assertEquals(Screen.HOME, trimmer.state.screen)
            assertNotNull(trimmer.state.error)
        }
        onMain { trimmer.open(Uri.fromFile(File(context.cacheDir, "已被刪除.mp3"))) }
        waitFor { it.error != null && it.screen == Screen.HOME }
        // 下載到一半的檔案：能聽的部分要能用
        onMain { trimmer.open(file(mp3.copyOf(mp3.size / 2))) }
        waitFor { it.screen == Screen.EDIT }
        assertEquals(1, tempFiles())
    }

    // ---- 工具 ----

    private fun load(seconds: Double = 10.0) {
        val song = file(TestAudio.wav(seconds))
        onMain { trimmer.open(song) }
        waitFor { it.screen == Screen.EDIT }
    }

    private fun file(content: ByteArray): Uri =
        Uri.fromFile(File(context.cacheDir, "song").apply { writeBytes(content) })

    private fun tempFiles() = context.noBackupFilesDir.listFiles()!!.count { it.name.endsWith(".pcm") }
    /** 包含還沒寫完（pending）的檔案。 */
    private fun savedFiles(): Int {
        val where = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE '%${ClipExporter.FOLDER}%'"
        val all = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val cursor = if (Build.VERSION.SDK_INT >= 30) {
            val query = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where)
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
            context.contentResolver.query(all, null, query, null)
        } else {
            @Suppress("DEPRECATION")
            context.contentResolver.query(MediaStore.setIncludePending(all), null, where, null, null)
        }
        return cursor!!.use { it.count }
    }

    private fun waitFor(condition: (UiState) -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!onMain { condition(trimmer.state) }) {
            check(System.currentTimeMillis() < deadline) { "等太久，停在 ${trimmer.state.screen} ${trimmer.state.error}" }
            Thread.sleep(20)
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }
}
