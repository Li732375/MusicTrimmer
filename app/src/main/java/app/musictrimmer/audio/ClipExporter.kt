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
import java.io.FileDescriptor
import java.io.IOException
import java.io.RandomAccessFile

class SavedClip(val uri: Uri, val displayName: String)

object ClipExporter {

    const val FOLDER = "音樂裁剪"
    const val MIME = "audio/mp4"

    /** 存成 Music/音樂裁剪/名稱.m4a。永遠是新檔案，不會動到原本的歌。失敗或取消時不留下半成品。 */
    fun export(
        context: Context,
        audio: DecodedAudio,
        selection: Selection,
        name: String,
        job: Job,
        onProgress: (Float) -> Unit,
    ): SavedClip {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.MIME_TYPE, MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/$FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        // Android 10 只要還有同名的舊紀錄（即使檔案已刪除）就會拒絕，所以換個編號再試
        val uri = (1..50).firstNotNullOfOrNull { n ->
            val suffix = if (n == 1) "" else " ($n)"
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, "${safeFileName(name)}$suffix.m4a")
            resolver.insert(collection, values)
        } ?: throw IOException("MediaStore insert failed")
        var finished = false
        try {
            val descriptor = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot open $uri")
            descriptor.use { encode(audio, selection, it.fileDescriptor, job, onProgress) }
            job.check()
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            finished = true
        } finally {
            if (!finished) resolver.delete(uri, null, null)
        }
        val savedName = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        return SavedClip(uri, savedName ?: "${safeFileName(name)}.m4a")
    }

    private fun encode(
        audio: DecodedAudio,
        selection: Selection,
        output: FileDescriptor,
        job: Job,
        onProgress: (Float) -> Unit,
    ) {
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC, audio.sampleRate, audio.channels
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, audio.channels * minOf(96_000, audio.sampleRate * 3))
        }
        val firstFrame = audio.frameAt(selection.startMs)
        val totalFrames = audio.frameAt(selection.endMs) - firstFrame
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var muxer: MediaMuxer? = null
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val mux = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            RandomAccessFile(audio.file, "r").use { file ->
                file.seek(firstFrame * audio.frameBytes)
                val info = MediaCodec.BufferInfo()
                var chunk = ByteArray(0)
                var framesRead = 0L
                var track = -1
                var inputDone = false
                var outputDone = false
                while (!outputDone) {
                    job.check()
                    while (!inputDone) { // 一次餵滿，編碼器才不會空等
                        val index = encoder.dequeueInputBuffer(0)
                        if (index < 0) break
                        val buffer = encoder.getInputBuffer(index)!!
                        val frames =
                            minOf((buffer.remaining() / audio.frameBytes).toLong(), totalFrames - framesRead).toInt()
                        val bytes = frames * audio.frameBytes
                        if (chunk.size < bytes) chunk = ByteArray(bytes)
                        file.readFully(chunk, 0, bytes)
                        buffer.put(chunk, 0, bytes)
                        val timeUs = framesRead * 1_000_000 / audio.sampleRate
                        framesRead += frames
                        inputDone = framesRead == totalFrames
                        val flags = if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                        encoder.queueInputBuffer(index, 0, bytes, timeUs, flags)
                        onProgress(framesRead.toFloat() / totalFrames)
                    }
                    val index = encoder.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = mux.addTrack(encoder.outputFormat)
                        mux.start()
                    } else if (index >= 0) {
                        val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (info.size > 0 && !isConfig) {
                            mux.writeSampleData(track, encoder.getOutputBuffer(index)!!, info)
                        }
                        encoder.releaseOutputBuffer(index, false)
                        outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    }
                }
            }
            mux.stop()
        } finally {
            muxer?.release()
            encoder.release()
        }
    }

    private const val TIMEOUT_US = 5_000L
}
