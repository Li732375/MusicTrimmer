package app.musictrimmer.audio

import java.io.OutputStream

/**
 * 把解碼後的 16-bit 取樣寫成 AAC 編碼器一定吃得下的格式
 * （最多雙聲道、最高 48 kHz、little-endian），同時計算波形。
 */
class PcmSink(private val out: OutputStream, sourceRate: Int, private val sourceChannels: Int) {

    private val decimation = (sourceRate + MAX_RATE - 1) / MAX_RATE
    private val reducedRate = sourceRate / decimation

    /** AAC 只支援固定幾種取樣率；其他的要轉換，否則存檔會變快或變慢。 */
    val sampleRate = AAC_RATES.firstOrNull { it >= reducedRate } ?: MAX_RATE
    val channels = minOf(sourceChannels, 2)
    var frames = 0L
        private set

    private val framesPerPeak = maxOf(1, sampleRate / PEAKS_PER_SECOND)
    private var peaks = FloatArray(4096)
    private var peakCount = 0
    private var currentPeak = 0
    private var framesInPeak = 0

    private val sums = FloatArray(2)
    private var pending = 0

    // 線性內插：position 是下一個輸出點在 previous(0) 與目前取樣(1) 之間的位置
    private val step = reducedRate.toDouble() / sampleRate
    private var position = 1.0
    private val previous = FloatArray(2)

    fun write(samples: ShortArray, count: Int) {
        val bytes = ByteArray(((count / sourceChannels / decimation + 1) / step + 2).toInt() * channels * 2)
        var n = 0
        var i = 0
        while (i + sourceChannels <= count) {
            if (sourceChannels > 2) {
                // 多聲道：把中央聲道（人聲）混入左右聲道
                val center = samples[i + 2] * 0.7f
                sums[0] += (samples[i] + center) / 1.7f
                sums[1] += (samples[i + 1] + center) / 1.7f
            } else {
                for (c in 0 until channels) sums[c] += samples[i + c].toFloat()
            }
            i += sourceChannels
            if (++pending == decimation) {
                while (position <= 1.0) {
                    for (c in 0 until channels) {
                        val now = sums[c] / decimation
                        val v = (previous[c] + (now - previous[c]) * position).toInt().coerceIn(-32768, 32767)
                        bytes[n++] = v.toByte()
                        bytes[n++] = (v shr 8).toByte()
                        currentPeak = maxOf(currentPeak, kotlin.math.abs(v))
                    }
                    frames++
                    if (++framesInPeak == framesPerPeak) pushPeak()
                    position += step
                }
                position -= 1.0
                for (c in 0 until channels) {
                    previous[c] = sums[c] / decimation
                    sums[c] = 0f
                }
                pending = 0
            }
        }
        out.write(bytes, 0, n)
    }

    /** 每 20 毫秒一個值，正規化到 0..1。 */
    fun finishPeaks(): FloatArray {
        if (framesInPeak > 0) pushPeak()
        val result = peaks.copyOf(peakCount)
        val max = result.maxOrNull() ?: 0f
        if (max > 0f) for (i in result.indices) result[i] /= max
        return result
    }

    private fun pushPeak() {
        if (peakCount == peaks.size) peaks = peaks.copyOf(peaks.size * 2)
        peaks[peakCount++] = currentPeak.toFloat()
        currentPeak = 0
        framesInPeak = 0
    }

    companion object {
        const val MAX_RATE = 48_000
        private val AAC_RATES =
            intArrayOf(8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, MAX_RATE)
        const val PEAKS_PER_SECOND = 50
    }
}
