package app.musictrimmer

import android.content.ContentUris
import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import app.musictrimmer.audio.AudioDecoder
import app.musictrimmer.audio.ClipExporter
import app.musictrimmer.audio.DecodedAudio
import app.musictrimmer.audio.Fade
import app.musictrimmer.audio.Job
import app.musictrimmer.audio.PcmPlayer
import app.musictrimmer.audio.SaveFormat
import app.musictrimmer.audio.SavedClip
import app.musictrimmer.audio.Selection
import app.musictrimmer.audio.UserFacingException
import app.musictrimmer.audio.spokenLength
import java.io.File
import java.text.Collator
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

enum class Screen { HOME, CHOOSE, LOADING, EDIT, SAVING, DONE }

data class UiState(
    val screen: Screen = Screen.HOME,
    val progress: Int = 0,
    /** null 表示還在尋找。 */
    val songs: List<Song>? = null,
    val songName: String = "",
    val peaks: FloatArray = FloatArray(0),
    val selection: Selection = Selection.whole(Selection.MIN_MS),
    val fade: Fade = Fade(),
    val format: SaveFormat = SaveFormat.M4A,
    val stepMs: Long = 1_000,
    val unsaved: Boolean = false,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val muted: Boolean = false,
    val saved: SavedClip? = null,
    val error: String? = null,
)

/**
 * App 的狀態與動作，和畫面分開；旋轉螢幕時由 Activity 保留下來。
 * 公開的函式都只在主執行緒呼叫，解碼、播放、存檔則在背景執行緒進行。
 */
class Trimmer(private val app: Context) {

    var onChange: (() -> Unit)? = null
    var state = UiState()
        private set
    val canUndo get() = history.isNotEmpty()

    private val main = Handler(Looper.getMainLooper())
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(PcmPlayer.attributes)
        .setOnAudioFocusChangeListener { change ->
            // 來電等情況：停下來，由使用者決定要不要再聽
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop()
        }
        .build()

    private val opened = app.getSharedPreferences("opened", Context.MODE_PRIVATE)
    private var audio: DecodedAudio? = null
    private var workJob: Job? = null
    private var playJob: Job? = null
    private var dragOrigin: Selection? = null
    @Volatile private var rescanned = false
    private val history = ArrayList<Selection>()

    init {
        deleteTempFiles()
    }

    // ---- 選音樂 ----

    /** 目前用哪種方式找歌；換一首時會停在原本的地方。 */
    var songView = SongView.RECENT
        private set
    /** 正在看的資料夾，null 表示正在選資料夾。 */
    var folder: String? = null
        private set

    fun showSongs(view: SongView, inFolder: String? = null) {
        songView = view
        folder = inFolder
        onChange?.invoke()
    }

    /** 列出手機裡的歌；需要先取得讀取音樂的權限。 */
    fun choose() {
        reset()
        set(UiState(screen = Screen.CHOOSE))
        workJob = run(
            work = {
                // 剛傳進手機的歌，系統可能還沒登記，或還沒讀出歌名和長度
                val songs = findSongs()
                if (songs.isEmpty() || !rescanned && songs.any { it.detail.endsWith(UNKNOWN_LENGTH) }) {
                    rescanned = true
                    rescan()
                    findSongs()
                } else songs
            },
            done = { set(state.copy(songs = it)) },
            failed = { e ->
                Log.w("MusicTrimmer", "Cannot list songs", e)
                set(state.copy(songs = emptyList()))
            },
        )
    }

    /** 請系統重新登記音樂常放的資料夾，最多等 [SCAN_SECONDS] 秒。 */
    private fun rescan() {
        val folders = app.getExternalFilesDirs(null).filterNotNull() // 內部空間和記憶卡
            .map { it.path.substringBefore("/Android/") }
            .flatMap { card -> listOf("Music", "Download").map { File(card, it) } }
            .filter { it.isDirectory }.map { it.path }
        val waiting = CountDownLatch(folders.size)
        MediaScannerConnection.scanFile(app, folders.toTypedArray(), null) { _, _ -> waiting.countDown() }
        waiting.await(SCAN_SECONDS, TimeUnit.SECONDS)
    }

    /** 只列出 [FORMATS] 裡的格式，鈴聲、通知音和太短的聲音不列。 */
    private fun findSongs(): List<Song> {
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val columns =
            arrayOf("_id", "title", "artist", "duration", "_display_name", "date_added", "relative_path", "volume_name")
        val songs = ArrayList<Song>()
        app.contentResolver.query(
            base, columns,
            "mime_type IN (${FORMATS.joinToString { "'$it'" }}) AND _size>0" +
                " AND is_ringtone IS NOT 1 AND is_notification IS NOT 1 AND is_alarm IS NOT 1" +
                " AND (duration IS NULL OR duration>${Selection.MIN_MS})",
            null, null,
        )?.use {
            while (it.moveToNext()) {
                val artist = it.getString(2)?.takeIf { a -> a != MediaStore.UNKNOWN_STRING }
                // 系統對 VBR MP3 只是估計，有些檔案則完全不知道
                val length = if (it.isNull(3)) UNKNOWN_LENGTH else "約 " + spokenLength(it.getLong(3))
                val uri = ContentUris.withAppendedId(base, it.getLong(0)).toString()
                val path = it.getString(6) ?: ""
                val volume = it.getString(7)
                songs += Song(
                    uri,
                    it.getString(1) ?: it.getString(4)?.substringBeforeLast('.') ?: "沒有名字的音樂",
                    if (artist == null) length else "$artist，$length",
                    "$volume/$path",
                    folderName(path, onCard = volume != MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    addedAt = it.getLong(5) * 1000,
                    openedAt = opened.getLong(uri, 0),
                )
            }
        }
        val collator = Collator.getInstance() // 依手機語言排序
        return songs.sortedWith { a, b -> collator.compare(a.title, b.title) }
    }

    fun open(uri: Uri, title: String? = null) {
        reset()
        set(UiState(screen = Screen.LOADING, songName = title ?: songName(uri)))
        workJob = run(
            work = { job ->
                val target = File.createTempFile(TEMP_PREFIX, ".pcm", tempDir)
                try {
                    AudioDecoder.decode(app, uri, target, job, progressReporter(job))
                } catch (e: Throwable) {
                    target.delete()
                    throw e
                }
            },
            done = { decoded ->
                audio = decoded
                if (title != null) rememberOpened(uri)
                set(state.copy(
                    screen = Screen.EDIT, peaks = decoded.peaks, selection = Selection.whole(decoded.durationMs),
                ))
            },
            failed = { e ->
                Log.w("MusicTrimmer", "Cannot open", e)
                val message = when {
                    e is UserFacingException -> e.message
                    spaceIsLow() -> "手機空間不夠。請先刪除一些不要的照片或影片，再試一次。"
                    else -> "這個檔案打不開，可能已經損壞，或手機不支援。請選另一個檔案。"
                }
                goHome()
                set(state.copy(error = message))
            },
        )
    }

    /** 記住從清單打開過的歌，之後排在「最近」前面。 */
    private fun rememberOpened(uri: Uri) {
        val edit = opened.edit().putLong(uri.toString(), System.currentTimeMillis())
        if (opened.all.size >= MAX_OPENED) opened.all.minByOrNull { it.value as Long }?.let { edit.remove(it.key) }
        edit.apply()
    }

    fun goHome() {
        reset()
        set(UiState())
    }

    private fun reset() {
        stop()
        workJob?.cancel()
        deleteTempFiles()
        audio = null
        history.clear()
    }

    // ---- 調整段落：每次改完都立刻試聽 ----

    fun nudgeStart(direction: Int) =
        change(state.selection.let { it.moveStart(it.startMs + direction * state.stepMs) }, isEnd = false)

    fun nudgeEnd(direction: Int) =
        change(state.selection.let { it.moveEnd(it.endMs + direction * state.stepMs) }, isEnd = true)

    fun startHere() = change(state.selection.placeStart(state.positionMs), isEnd = false)
    fun endHere() = change(state.selection.placeEnd(state.positionMs), isEnd = true)

    fun setStep(ms: Long) = set(state.copy(stepMs = ms))

    fun beginDrag() {
        stop()
        dragOrigin = state.selection
    }

    fun dragTo(ms: Long, isEnd: Boolean) = set(
        state.copy(selection = state.selection.let { if (isEnd) it.moveEnd(ms) else it.moveStart(ms) })
    )

    fun finishDrag(isEnd: Boolean) {
        val dragged = state.selection
        state = state.copy(selection = dragOrigin ?: return)
        dragOrigin = null
        change(dragged, isEnd)
    }

    fun undo() {
        if (history.isEmpty()) return
        stop()
        val previous = history.removeAt(history.size - 1)
        set(state.copy(selection = previous, unsaved = canUndo || state.fade.isOn))
    }

    private fun change(new: Selection, isEnd: Boolean) {
        if (new == state.selection) return
        history.add(state.selection)
        if (history.size > 100) history.removeAt(0)
        set(state.copy(selection = new, unsaved = true))
        preview(isEnd)
    }

    fun toggleFadeIn() = changeFade(state.fade.copy(atStart = !state.fade.atStart), isEnd = false)
    fun toggleFadeOut() = changeFade(state.fade.copy(atEnd = !state.fade.atEnd), isEnd = true)

    /** 換秒數後播給使用者聽；開頭和結尾都有時，播開頭。 */
    fun setFadeLength(ms: Long) =
        changeFade(state.fade.copy(ms = ms.coerceIn(Fade.MIN_MS, Fade.MAX_MS)), isEnd = !state.fade.atStart)

    private fun changeFade(new: Fade, isEnd: Boolean) {
        set(state.copy(fade = new, unsaved = true))
        preview(isEnd)
    }

    /** 改開頭：從新的開頭播。改結尾：只播最後幾秒，馬上知道停在哪裡；有淡出時多播一點才聽得出來。 */
    private fun preview(isEnd: Boolean) {
        val s = state.selection
        val length = END_PREVIEW_MS + if (state.fade.atEnd) state.fade.ms else 0
        play(if (isEnd) maxOf(s.startMs, s.endMs - length) else s.startMs, s.endMs, state.fade, settleMs = 250)
    }

    // ---- 試聽 ----

    fun playClip() = play(state.selection.startMs, state.selection.endMs, state.fade)
    fun playSongFrom(ms: Long) = play(ms, state.selection.totalMs)

    /** 聽整首歌時不套用 [fade]，才聽得清楚要從哪裡剪。 */
    private fun play(fromMs: Long, toMs: Long, fade: Fade = Fade(), settleMs: Long = 0) {
        val source = audio ?: return
        val clip = state.selection
        playJob?.cancel()
        if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            stop()
            set(state.copy(error = "現在不能播放，可能正在通話中。請等一下再試。"))
            return
        }
        val muted = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        set(state.copy(playing = true, positionMs = fromMs, muted = muted))
        playJob = run(
            work = { job ->
                Thread.sleep(settleMs) // 連續按按鈕時，只播最後一次
                job.check()
                PcmPlayer.play(source, fromMs, toMs, clip, fade, job) { ms ->
                    main.post { if (!job.cancelled) set(state.copy(positionMs = ms)) }
                }
            },
            done = { stop() },
            failed = {
                stop()
                set(state.copy(error = "聲音播不出來。請關掉其他正在播放的程式，再試一次。"))
            },
        )
    }

    fun stop() {
        playJob?.cancel()
        playJob = null
        audioManager.abandonAudioFocusRequest(focusRequest)
        if (state.playing) set(state.copy(playing = false, muted = false))
    }

    // ---- 存檔 ----

    fun setFormat(format: SaveFormat) = set(state.copy(format = format))

    fun save(name: String) {
        val source = audio ?: return
        if (state.screen != Screen.EDIT) return // 連按兩下只存一次
        stop()
        val (selection, fade, format) = Triple(state.selection, state.fade, state.format)
        set(state.copy(screen = Screen.SAVING, progress = 0))
        workJob = run(
            work = { job -> ClipExporter.export(app, source, selection, name, job, format, fade, progressReporter(job)) },
            done = { clip -> set(state.copy(screen = Screen.DONE, saved = clip, unsaved = false)) },
            failed = { e ->
                Log.w("MusicTrimmer", "Cannot save", e)
                set(state.copy(
                    screen = Screen.EDIT,
                    error = when {
                        e is UserFacingException -> e.message
                        spaceIsLow() -> "手機空間不夠，沒有存成功。您選好的段落還在，清出空間後再按一次「存起來」。"
                        else -> "沒有存成功。您選好的段落還在，請再按一次「存起來」。"
                    },
                ))
            },
            // 快存好時才按取消：檔案已經在手機裡了，要刪掉
            dropped = { clip -> Thread { ClipExporter.delete(app, clip) }.start() },
        )
    }

    fun backToEdit() {
        stop()
        workJob?.cancel()
        set(state.copy(screen = Screen.EDIT))
    }

    fun dismissError() = set(state.copy(error = null))

    fun close() {
        onChange = null
        reset()
    }

    // ---- 其他 ----

    private fun set(new: UiState) {
        state = new
        onChange?.invoke()
    }

    /** 在背景執行 [work]，結果回到主執行緒；取消後就不再回報，來不及停下的結果交給 [dropped]。 */
    private fun <T> run(
        work: (Job) -> T, done: (T) -> Unit, failed: (Throwable) -> Unit, dropped: (T) -> Unit = {},
    ): Job {
        val job = Job()
        Thread {
            try {
                val result = work(job)
                main.post { if (!job.cancelled) done(result) else dropped(result) }
            } catch (_: CancellationException) {
            } catch (e: Throwable) { // 包含記憶體不足：說明打不開，不要閃退
                main.post { if (!job.cancelled) failed(e) }
            }
        }.start()
        return job
    }

    private fun progressReporter(job: Job): (Float) -> Unit {
        var last = 0
        return { fraction ->
            val percent = (fraction * 100).toInt()
            if (percent != last) {
                last = percent
                main.post { if (!job.cancelled) set(state.copy(progress = percent)) }
            }
        }
    }

    private fun songName(uri: Uri): String {
        val name = try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) {
            null
        }
        return name?.substringBeforeLast('.')?.ifBlank { null } ?: "我的音樂"
    }

    /** 不放在快取資料夾，否則手機空間緊張時，系統會在使用中把它清掉。 */
    private val tempDir get() = app.noBackupFilesDir

    private fun spaceIsLow() = tempDir.usableSpace < 20L * 1024 * 1024

    private fun deleteTempFiles() {
        tempDir.listFiles()?.forEach { if (it.name.startsWith(TEMP_PREFIX)) it.delete() }
    }

    companion object {
        /** 能剪的格式：Android 內建就能解碼的。同一種格式，不同手機登記的名稱不一樣。 */
        val FORMATS = arrayOf(
            "audio/mpeg", "audio/mp3", // MP3
            "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/mp4a-latm", // M4A
            "audio/aac", "audio/x-aac", "audio/aac-adts", // AAC
            "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave", // WAV
            "audio/flac", "audio/x-flac", // FLAC
            "audio/ogg", "application/ogg", "audio/x-ogg", "audio/vorbis", "audio/opus", // OGG、Opus
            "audio/amr", "audio/amr-wb", "audio/3gpp", // 錄音
        )
        private const val MAX_OPENED = 200
        private const val TEMP_PREFIX = "decoded"
        private const val END_PREVIEW_MS = 3_000L
        private const val UNKNOWN_LENGTH = "長度不明"
        private const val SCAN_SECONDS = 15L
    }
}
