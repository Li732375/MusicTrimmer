package app.musictrimmer.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 解碼完成的歌曲。試聽和存檔都讀同一份 PCM，所以聽到的就是存下來的。 */
class DecodedAudio(
    val file: File,
    val sampleRate: Int,
    val channels: Int,
    val frames: Long,
    val peaks: FloatArray,
) {
    val frameBytes get() = channels * 2
    val durationMs get() = frames * 1000 / sampleRate
    fun frameAt(ms: Long) = (ms * sampleRate / 1000).coerceIn(0, frames)
}

/** 訊息會直接顯示給使用者，必須是白話，並說明怎麼解決。 */
class UserFacingException(message: String) : Exception(message)

object AudioDecoder {

    fun decode(
        context: Context,
        uri: Uri,
        target: File,
        job: Job,
        onProgress: (Float) -> Unit,
    ): DecodedAudio {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw UserFacingException("這個檔案裡沒有音樂。請選另一個檔案。")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val durationUs =
                if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

            val neededBytes = durationUs / 1_000_000 * PcmSink.MAX_RATE * 4 + SPARE_BYTES
            fun checkSpace(bytes: Long) {
                if (context.noBackupFilesDir.usableSpace < bytes) {
                    throw UserFacingException("手機空間不夠。請先刪除一些不要的照片或影片，再試一次。")
                }
            }
            checkSpace(neededBytes)

            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            return target.outputStream().buffered(1 shl 16).use { out ->
                var sink: PcmSink? = null
                var shorts = ShortArray(0)
                var nextSpaceCheck = 0L
                decoder.runToEnd(format, 0, job, object : CodecWork {
                    private lateinit var output: MediaFormat

                    override fun onFormat(format: MediaFormat) {
                        output = format
                    }

                    override fun onInput(codec: MediaCodec, index: Int): Boolean {
                        val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            return true
                        }
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                        return false
                    }

                    override fun onOutput(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                        if (info.size == 0) return
                        if (!::output.isInitialized) output = codec.outputFormat
                        val buffer = codec.getOutputBuffer(index)!!
                        buffer.position(info.offset).limit(info.offset + info.size)
                        val encoding =
                            if (output.containsKey(MediaFormat.KEY_PCM_ENCODING))
                                output.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            else AudioFormat.ENCODING_PCM_16BIT
                        if (shorts.size < info.size) shorts = ShortArray(info.size)
                        val count = toShorts(buffer, encoding, shorts)
                        val s = sink ?: newSink(out, output).also { sink = it }
                        s.write(shorts, count)
                        // 檔案寫的長度可能是假的，邊解邊看，不把手機塞滿
                        if (s.frames >= nextSpaceCheck) {
                            checkSpace(SPARE_BYTES)
                            nextSpaceCheck = s.frames + SPACE_CHECK_FRAMES
                        }
                        if (durationUs > 0) {
                            onProgress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        }
                    }
                })

                val s = sink
                if (s == null || s.frames * 1000 / s.sampleRate <= Selection.MIN_MS) {
                    throw UserFacingException("這段聲音太短了，沒辦法裁剪。請選長一點的音樂。")
                }
                DecodedAudio(target, s.sampleRate, s.channels, s.frames, s.finishPeaks())
            }
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    /** 檔案裡寫的數字不能全信：離譜的取樣率會讓轉換後的資料大到用光記憶體。 */
    private fun newSink(out: OutputStream, format: MediaFormat): PcmSink {
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        if (rate !in 4_000..768_000 || channels !in 1..32) throw IOException("Bad format: $rate Hz, $channels channels")
        return PcmSink(out, rate, channels)
    }

    private fun toShorts(buffer: ByteBuffer, encoding: Int, into: ShortArray): Int {
        buffer.order(ByteOrder.nativeOrder())
        var n = 0
        when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT ->
                while (buffer.remaining() >= 4) {
                    into[n++] = (buffer.getFloat() * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                }
            AudioFormat.ENCODING_PCM_8BIT ->
                while (buffer.hasRemaining()) {
                    into[n++] = (((buffer.get().toInt() and 0xFF) - 128) shl 8).toShort()
                }
            ENCODING_24BIT ->
                while (buffer.remaining() >= 3) {
                    buffer.get()
                    into[n++] = buffer.getShort()
                }
            ENCODING_32BIT ->
                while (buffer.remaining() >= 4) into[n++] = (buffer.getInt() shr 16).toShort()
            else -> {
                val view = buffer.asShortBuffer()
                n = view.remaining()
                view.get(into, 0, n)
            }
        }
        return n
    }

    // AudioFormat.ENCODING_PCM_24BIT_PACKED / _32BIT，API 31 才有名稱
    private const val ENCODING_24BIT = 21
    private const val ENCODING_32BIT = 22
    private const val SPARE_BYTES = 50L * 1024 * 1024
    private const val SPACE_CHECK_FRAMES = 2_000_000L // 最多約 8 MB
}
