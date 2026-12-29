package app.musictrimmer

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** 產生測試用的聲音：前半段靜音，後半段 440 Hz。 */
object TestAudio {

    fun asset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).readBytes()

    private fun sample(frame: Int, frames: Int, rate: Int) =
        if (frame < frames / 2) 0.0 else sin(2 * PI * 440 * frame / rate) * 0.5

    /** [bits] 為 8、16、24，或 32（浮點數）。 */
    fun wav(seconds: Double = 10.0, rate: Int = 44_100, channels: Int = 2, bits: Int = 16): ByteArray {
        val frames = (rate * seconds).toInt()
        val frameBytes = channels * bits / 8
        val b = ByteBuffer.allocate(44 + frames * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + frames * frameBytes).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(if (bits == 32) 3 else 1).putShort(channels.toShort()).putInt(rate)
        b.putInt(rate * frameBytes).putShort(frameBytes.toShort()).putShort(bits.toShort())
        b.put("data".toByteArray()).putInt(frames * frameBytes)
        for (i in 0 until frames) {
            val v = sample(i, frames, rate)
            repeat(channels) {
                when (bits) {
                    8 -> b.put((v * 127 + 128).toInt().toByte())
                    16 -> b.putShort((v * 32_767).toInt().toShort())
                    24 -> (v * 8_388_607).toInt().let { b.put(it.toByte()).put((it shr 8).toByte()).put((it shr 16).toByte()) }
                    else -> b.putFloat(v.toFloat())
                }
            }
        }
        return b.array()
    }

    /** 用手機內建的編碼器產生壓縮檔；[container] 為 null 時直接寫出編碼器的輸出（FLAC）。 */
    fun encode(target: File, mime: String, rate: Int, channels: Int, bitRate: Int, container: Int?) {
        val pcm = wav(rate = rate, channels = channels).let { it.copyOfRange(44, it.size) }
        val format = MediaFormat.createAudioFormat(mime, rate, channels).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }
        }
        val codec = MediaCodec.createEncoderByType(mime)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = container?.let { MediaMuxer(target.path, it) }
        val raw = if (muxer == null) target.outputStream() else null
        val info = MediaCodec.BufferInfo()
        var read = 0
        var track = -1
        var inputDone = false
        while (true) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(5_000)
                if (i >= 0) {
                    val buffer = codec.getInputBuffer(i)!!
                    val n = minOf(buffer.remaining() / (channels * 2) * channels * 2, pcm.size - read)
                    buffer.put(pcm, read, n)
                    val time = read / (channels * 2) * 1_000_000L / rate
                    read += n
                    inputDone = read == pcm.size
                    codec.queueInputBuffer(i, 0, n, time, if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                }
            }
            val o = codec.dequeueOutputBuffer(info, 5_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && muxer != null) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            } else if (o >= 0) {
                val buffer = codec.getOutputBuffer(o)!!
                val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                if (info.size > 0) {
                    if (raw != null) raw.write(ByteArray(info.size).also { buffer.position(info.offset); buffer.get(it) })
                    else if (!config) muxer!!.writeSampleData(track, buffer, info)
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        raw?.close()
        muxer?.stop()
        muxer?.release()
        codec.release()
    }
}
