package app.musictrimmer.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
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
            if (context.cacheDir.usableSpace < neededBytes) {
                throw UserFacingException("手機空間不夠。請先刪除一些不要的照片或影片，再試一次。")
            }

            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            return target.outputStream().buffered(1 shl 16).use { out ->
                var sink: PcmSink? = null
                var outputFormat = decoder.outputFormat
                var shorts = ShortArray(0)
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false

                while (!outputDone) {
                    job.check()
                    while (!inputDone) { // 一次餵滿，解碼器才不會空等
                        val index = decoder.dequeueInputBuffer(0)
                        if (index < 0) break
                        val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                    val index = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        outputFormat = decoder.outputFormat
                    } else if (index >= 0) {
                        if (info.size > 0) {
                            val buffer = decoder.getOutputBuffer(index)!!
                            buffer.position(info.offset).limit(info.offset + info.size)
                            val encoding =
                                if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING))
                                    outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                else AudioFormat.ENCODING_PCM_16BIT
                            if (shorts.size < info.size) shorts = ShortArray(info.size)
                            val count = toShorts(buffer, encoding, shorts)
                            val s = sink ?: PcmSink(
                                out,
                                outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                                outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                            ).also { sink = it }
                            s.write(shorts, count)
                            if (durationUs > 0) {
                                onProgress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                            }
                        }
                        decoder.releaseOutputBuffer(index, false)
                        outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    }
                }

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
    private const val TIMEOUT_US = 5_000L
    private const val SPARE_BYTES = 50L * 1024 * 1024
}
