package app.musictrimmer.audio

import java.io.Closeable
import java.io.RandomAccessFile

/** 開頭漸漸變大聲（淡入）、結尾漸漸變小聲（淡出），各花 [ms] 毫秒。 */
data class Fade(val atStart: Boolean = false, val atEnd: Boolean = false, val ms: Long = DEFAULT_MS) {

    val isOn get() = atStart || atEnd

    /**
     * 段落裡某個位置的音量，0 到 1。單位不限，只要 [position]、[length] 和 [fadeLength] 一致。
     * 用平方曲線，聽起來比直線自然。
     */
    fun gain(position: Long, length: Long, fadeLength: Long): Float {
        var gain = 1f
        if (atStart && position < fadeLength) gain = position.toFloat() / fadeLength
        if (atEnd && length - position < fadeLength) gain *= (length - position).toFloat() / fadeLength
        return if (gain <= 0f) 0f else gain * gain
    }

    companion object {
        const val DEFAULT_MS = 3_000L
        const val MIN_MS = 1_000L
        const val MAX_MS = 20_000L
        /** 段落很短時，淡入和淡出各佔一半，不會重疊。 */
        fun lengthFor(clipLength: Long, full: Long) = minOf(full, clipLength / 2)
    }
}

/**
 * 從頭到尾讀出一段聲音。試聽和存檔都用它，所以聽到的就是存下來的。
 * [clip] 是淡入淡出的範圍，可以只從中間開始讀。
 */
class ClipReader(
    private val audio: DecodedAudio, fromMs: Long, toMs: Long, clip: Selection, private val fade: Fade,
) : Closeable {
    private val firstFrame = audio.frameAt(fromMs)
    val totalFrames = audio.frameAt(toMs) - firstFrame
    var framesRead = 0L
        private set

    private val clipStart = audio.frameAt(clip.startMs)
    private val clipFrames = audio.frameAt(clip.endMs) - clipStart
    private val fadeFrames = Fade.lengthFor(clipFrames, fade.ms * audio.sampleRate / 1000)
    private val file = RandomAccessFile(audio.file, "r").apply { seek(firstFrame * audio.frameBytes) }

    /** 讀進 [into]，最多 [maxFrames] 格，回傳讀到幾格；0 表示讀完了。 */
    fun read(into: ByteArray, maxFrames: Int): Int {
        val frames = minOf(maxFrames.toLong(), totalFrames - framesRead).toInt()
        file.readFully(into, 0, frames * audio.frameBytes)
        if (fade.isOn) applyFade(into, frames)
        framesRead += frames
        return frames
    }

    private fun applyFade(bytes: ByteArray, frames: Int) {
        val start = firstFrame + framesRead - clipStart
        for (f in 0 until frames) {
            val gain = fade.gain(start + f, clipFrames, fadeFrames)
            if (gain == 1f) continue
            for (i in f * audio.frameBytes until (f + 1) * audio.frameBytes step 2) {
                val v = (((bytes[i].toInt() and 0xFF) or (bytes[i + 1].toInt() shl 8)) * gain).toInt()
                bytes[i] = v.toByte()
                bytes[i + 1] = (v shr 8).toByte()
            }
        }
    }

    override fun close() = file.close()
}
