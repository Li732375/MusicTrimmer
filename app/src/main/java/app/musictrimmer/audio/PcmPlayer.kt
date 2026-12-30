package app.musictrimmer.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

object PcmPlayer {

    val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    /** 播放一段聲音，播完才返回；取消 [job] 就會停止。[clip] 是淡入淡出的範圍。 */
    fun play(
        audio: DecodedAudio, fromMs: Long, toMs: Long, clip: Selection, fade: Fade, job: Job, onPosition: (Long) -> Unit,
    ) {
        val totalFrames = audio.frameAt(toMs) - audio.frameAt(fromMs)
        if (totalFrames <= 0) return

        val mask = if (audio.channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val bufferBytes =
            AudioTrack.getMinBufferSize(audio.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT) * 2
        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(audio.sampleRate)
                    .setChannelMask(mask)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        fun playedFrames() = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        fun report() = onPosition(
            fromMs + playedFrames().coerceAtMost(totalFrames) * 1000 / audio.sampleRate
        )

        try {
            ClipReader(audio, fromMs, toMs, clip, fade).use { reader ->
                track.play()
                val chunk = ByteArray(1024 * audio.frameBytes)
                while (true) {
                    job.check()
                    val frames = reader.read(chunk, 1024)
                    if (frames == 0) break
                    if (track.write(chunk, 0, frames * audio.frameBytes) < 0) return
                    report()
                }
            }
            // 補一段靜音把最後的聲音推出去，再等它真的播完
            track.write(ByteArray(bufferBytes), 0, bufferBytes, AudioTrack.WRITE_NON_BLOCKING)
            var last = -1L
            var stalled = 0
            while (playedFrames() < totalFrames && stalled < 50) {
                val now = playedFrames()
                stalled = if (now == last) stalled + 1 else 0
                last = now
                report()
                job.check()
                Thread.sleep(20)
            }
        } finally {
            track.pause()
            track.flush()
            track.release()
        }
    }
}
