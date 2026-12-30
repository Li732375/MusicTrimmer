package app.musictrimmer.audio

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 可以存成的格式。[folder] 是手機裡的大資料夾，鈴聲要放對地方，手機的鈴聲設定才找得到。 */
enum class SaveFormat(
    val label: String, val purpose: String, val extension: String, val mime: String, val folder: String,
) {
    M4A("M4A", "一般手機都能聽", "m4a", "audio/mp4", Environment.DIRECTORY_MUSIC),
    MP3("MP3", "車上音響、舊的播放器", "mp3", "audio/mpeg", Environment.DIRECTORY_MUSIC),
    WAV("WAV", "音質不變，但檔案很大", "wav", "audio/x-wav", Environment.DIRECTORY_MUSIC),
    RINGTONE("手機鈴聲", "給 Android 手機，MP3 檔", "mp3", "audio/mpeg", Environment.DIRECTORY_RINGTONES),
    IPHONE_RINGTONE("iPhone 鈴聲", "M4R 檔，要在 30 秒以內", "m4r", "audio/mp4", Environment.DIRECTORY_DOWNLOADS),
}

class SavedClip(val uri: Uri, val displayName: String, val format: SaveFormat)

object ClipExporter {

    const val FOLDER = "音樂裁剪"

    /**
     * 存進 [SaveFormat.folder] 裡的「音樂裁剪」。永遠是新檔案，不會動到原本的歌。失敗或取消時不留下半成品。
     * 一次只做一件：剛取消就再存同一個名字時，前一次收拾完才開始，否則兩次會搶同一個暫存檔。
     */
    @Synchronized
    fun export(
        context: Context,
        audio: DecodedAudio,
        selection: Selection,
        name: String,
        job: Job,
        format: SaveFormat = SaveFormat.M4A,
        fade: Fade = Fade(),
        onProgress: (Float) -> Unit,
    ): SavedClip {
        checkSize(context, audio, selection, format)
        val resolver = context.contentResolver
        val isIphone = format == SaveFormat.IPHONE_RINGTONE
        val values = ContentValues().apply {
            // m4r 要用系統自己認定的類型，否則會在檔名後面多加 .m4a，或登記不到檔案大小
            val mime = if (isIphone) MimeTypeMap.getSingleton().getMimeTypeFromExtension(format.extension) else format.mime
            put(MediaStore.MediaColumns.MIME_TYPE, mime ?: "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${format.folder}/$FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val collection =
            if (isIphone) MediaStore.Downloads.getContentUri(volume) else MediaStore.Audio.Media.getContentUri(volume)
        // Android 10 只要還有同名的舊紀錄（即使檔案已刪除）就會拒絕，所以換個編號再試
        val uri = (1..50).firstNotNullOfOrNull { n ->
            val suffix = if (n == 1) "" else " ($n)"
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, "${safeFileName(name)}$suffix.${format.extension}")
            resolver.insert(collection, values)
        } ?: throw IOException("MediaStore insert failed")
        var finished = false
        try {
            val descriptor = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot open $uri")
            descriptor.use {
                ClipReader(audio, selection.startMs, selection.endMs, selection, fade).use { clip ->
                    when (format) {
                        SaveFormat.M4A, SaveFormat.IPHONE_RINGTONE ->
                            encodeAac(audio, clip, it.fileDescriptor, job, onProgress)
                        SaveFormat.MP3, SaveFormat.RINGTONE -> writeFile(it.fileDescriptor) { out ->
                            val encoder = Mp3Encoder(out, audio.sampleRate, audio.channels, clip.totalFrames)
                            copy(audio, clip, job, onProgress, encoder::write)
                            encoder.finish()
                        }
                        SaveFormat.WAV -> writeFile(it.fileDescriptor) { out ->
                            out.write(wavHeader(audio, clip.totalFrames * audio.frameBytes))
                            copy(audio, clip, job, onProgress) { bytes, frames ->
                                out.write(bytes, 0, frames * audio.frameBytes)
                            }
                        }
                    }
                }
            }
            job.check()
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            finished = true
        } finally {
            if (!finished) resolver.delete(uri, null, null)
        }
        val savedName = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        return SavedClip(uri, savedName ?: "${safeFileName(name)}.${format.extension}", format)
    }

    @Synchronized
    fun delete(context: Context, clip: SavedClip) {
        try {
            context.contentResolver.delete(clip.uri, null, null)
        } catch (e: Exception) {
            Log.w("MusicTrimmer", "Cannot delete cancelled clip", e)
        }
    }

    /** WAV 很大，先確認放得下，不要存到一半才失敗。 */
    private fun checkSize(context: Context, audio: DecodedAudio, selection: Selection, format: SaveFormat) {
        if (format != SaveFormat.WAV) return
        val bytes = (audio.frameAt(selection.endMs) - audio.frameAt(selection.startMs)) * audio.frameBytes
        if (bytes > Int.MAX_VALUE - 1_000) {
            throw UserFacingException("這段太長了，沒辦法存成 WAV。請改選 M4A 或 MP3。")
        }
        if ((context.getExternalFilesDir(null) ?: context.filesDir).usableSpace < bytes + 20L * 1024 * 1024) {
            throw UserFacingException("手機空間不夠存成 WAV。請改選 M4A 或 MP3，檔案會小很多。")
        }
    }

    private fun writeFile(target: FileDescriptor, write: (OutputStream) -> Unit) {
        val out = FileOutputStream(target).buffered(1 shl 16)
        write(out)
        out.flush()
    }

    private fun copy(
        audio: DecodedAudio, clip: ClipReader, job: Job, onProgress: (Float) -> Unit, write: (ByteArray, Int) -> Unit,
    ) {
        val chunk = ByteArray(4_096 * audio.frameBytes)
        while (true) {
            job.check()
            val frames = clip.read(chunk, 4_096)
            if (frames == 0) return
            write(chunk, frames)
            onProgress(clip.framesRead.toFloat() / clip.totalFrames)
        }
    }

    private fun wavHeader(audio: DecodedAudio, dataBytes: Long): ByteArray =
        ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt((36 + dataBytes).toInt()).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(audio.channels.toShort())
            .putInt(audio.sampleRate).putInt(audio.sampleRate * audio.frameBytes)
            .putShort(audio.frameBytes.toShort()).putShort(16)
            .put("data".toByteArray()).putInt(dataBytes.toInt()).array()

    private fun encodeAac(
        audio: DecodedAudio, clip: ClipReader, output: FileDescriptor, job: Job, onProgress: (Float) -> Unit,
    ) {
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC, audio.sampleRate, audio.channels
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, audio.channels * minOf(96_000, audio.sampleRate * 3))
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var muxer: MediaMuxer? = null
        try {
            val mux = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            encoder.runToEnd(format, MediaCodec.CONFIGURE_FLAG_ENCODE, job, object : CodecWork {
                private var chunk = ByteArray(0)
                private var track = -1

                override fun onFormat(format: MediaFormat) {
                    track = mux.addTrack(format)
                    mux.start()
                }

                override fun onInput(codec: MediaCodec, index: Int): Boolean {
                    val buffer = codec.getInputBuffer(index)!!
                    val room = buffer.remaining() / audio.frameBytes
                    if (chunk.size < room * audio.frameBytes) chunk = ByteArray(room * audio.frameBytes)
                    val timeUs = clip.framesRead * 1_000_000 / audio.sampleRate
                    val bytes = clip.read(chunk, room) * audio.frameBytes
                    buffer.put(chunk, 0, bytes)
                    val last = clip.framesRead == clip.totalFrames
                    codec.queueInputBuffer(
                        index, 0, bytes, timeUs, if (last) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                    )
                    onProgress(clip.framesRead.toFloat() / clip.totalFrames)
                    return last
                }

                override fun onOutput(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (info.size > 0 && !isConfig) {
                        mux.writeSampleData(track, codec.getOutputBuffer(index)!!, info)
                    }
                }
            })
            mux.stop()
        } finally {
            muxer?.release()
            encoder.release()
        }
    }
}
