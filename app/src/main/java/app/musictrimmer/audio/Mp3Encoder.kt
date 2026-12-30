// SPDX-License-Identifier: LGPL-2.0-or-later
// 改寫自 Shine 4.0.1 品質等級 0 的做法，授權全文見 LICENSES/LGPL-2.0.txt。
// 來源：https://github.com/toots/shine 。原作者 Gabriel Bouvigne、Pete Everett、Patrick Roberts 等人。
// 2026-12-30 由 Eagle Li 與 Claude 改寫成 Kotlin，改用浮點數計算，只留下 App 需要的部分。
package app.musictrimmer.audio

import java.io.OutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Android 沒有內建 MP3 編碼器，所以自己做。固定位元率，不分析聽覺遮蔽，改用較高的位元率換取音質。
 * [totalFrames] 要先知道，才能在檔頭寫下正確的長度。取樣率必須是 [PcmSink] 會產生的那幾種。
 */
class Mp3Encoder(
    private val out: OutputStream, private val rate: Int, private val channels: Int, private val totalFrames: Long,
) {
    private val rateIndex = RATES.indexOf(rate).also { require(it >= 0 && channels in 1..2) }
    /** 3 是 MPEG-1，2 是 MPEG-2，0 是 MPEG-2.5。 */
    private val version = intArrayOf(3, 2, 0)[rateIndex / 3]
    private val granules = if (version == 3) 2 else 1
    private val framesPerBlock = granules * GRANULE
    private val kbps = when (version) {
        3 -> 128 * channels
        2 -> 80 * channels
        else -> 64
    }
    private val bitrateIndex = when (version) {
        3 -> if (channels == 2) 13 else 9
        2 -> if (channels == 2) 14 else 9
        else -> 8
    }
    private val sideBytes = 4 + if (version == 3) (if (channels == 2) 32 else 17) else (if (channels == 2) 17 else 9)
    private val blockBytes = granules * 72_000 * kbps / rate
    private val blockRemainder = granules * 72_000 * kbps % rate
    private val bands = BANDS[rateIndex]
    /** 20 kHz 以上人聽不到，不浪費位元。 */
    private val usedLines = minOf(GRANULE.toLong(), 20_000L * 2 * GRANULE / rate).toInt()

    private val blocks = (totalFrames + ENCODER_DELAY + DECODER_DELAY + framesPerBlock - 1) / framesPerBlock
    private val pcm = Array(channels) { FloatArray(framesPerBlock) }
    private var filled = 0
    private var received = 0L
    private var paddingLag = 0

    private val history = Array(channels) { FloatArray(GRANULE + HISTORY) }
    private var previous = Array(channels) { FloatArray(GRANULE) }
    private val subbands = FloatArray(GRANULE)
    private val folded = FloatArray(64)
    private val block = FloatArray(36)

    private val spectrum = FloatArray(GRANULE)
    private val powered = FloatArray(GRANULE) // |x| 的 3/4 次方
    private val quantized = IntArray(GRANULE)
    private var bigValues = 0
    private var quads = 0
    private var quadTable = 32
    private var region0 = 0
    private var region1 = 0
    private val regionEnd = IntArray(3)
    private val tables = IntArray(3)

    private val main = BitWriter(4_096)
    private val header = BitWriter(64)

    init {
        writeInfoBlock()
    }

    /** [bytes] 是 16-bit little-endian，左右聲道交錯。 */
    fun write(bytes: ByteArray, frames: Int) {
        var i = 0
        repeat(frames) {
            for (c in 0 until channels) {
                pcm[c][filled] = ((bytes[i].toInt() and 0xFF) or (bytes[i + 1].toInt() shl 8)) / 32_768f
                i += 2
            }
            if (++filled == framesPerBlock) encodeBlock()
        }
        received += frames
    }

    /** 補靜音，讓播放器能放完最後的聲音。 */
    fun finish() {
        check(received == totalFrames)
        var silence = blocks * framesPerBlock - totalFrames
        while (silence-- > 0) {
            for (c in 0 until channels) pcm[c][filled] = 0f
            if (++filled == framesPerBlock) encodeBlock()
        }
    }

    private fun encodeBlock() {
        filled = 0
        paddingLag += blockRemainder
        val padded = paddingLag >= rate
        if (padded) paddingLag -= rate
        val size = blockBytes + if (padded) 1 else 0

        header.clear()
        writeHeader(header, padded)
        header.put(0, if (version == 3) 9 else 8) // 每一塊都獨立，不借用前一塊的空間
        header.put(0, if (version == 3) (if (channels == 2) 3 + 8 else 5 + 4) else (if (channels == 2) 2 else 1))
        main.clear()
        val capacity = (size - sideBytes) * 8
        var left = granules * channels
        for (granule in 0 until granules) for (c in 0 until channels) {
            analyze(c, granule)
            // 前面沒用完的位元，留給後面的聲音
            encodeGranule(minOf(MAX_GRANULE_BITS, (capacity - main.bits) / left--))
        }
        out.write(header.bytes, 0, sideBytes)
        out.write(main.bytes, 0, size - sideBytes)
    }

    // ---- 聲音轉成頻譜 ----

    /** 結果放在 [spectrum]。 */
    private fun analyze(channel: Int, granule: Int) {
        val x = history[channel] // 最新的在最前面
        val input = pcm[channel]
        System.arraycopy(x, 0, x, GRANULE, HISTORY)
        for (i in 0 until GRANULE) x[GRANULE - 1 - i] = input[granule * GRANULE + i]

        val now = subbands
        for (step in 0 until 18) {
            val base = 32 * (17 - step)
            for (i in 0 until 64) {
                var sum = 0f
                var j = i
                while (j < 512) {
                    sum += x[base + j] * WINDOW[j]
                    j += 64
                }
                folded[i] = sum
            }
            for (band in 0 until 32) {
                val row = band * 32
                var sum = folded[16]
                for (n in 1..16) sum += (folded[16 + n] + folded[16 - n]) * MATRIX[row + n]
                for (n in 17..31) sum += (folded[16 + n] - folded[80 - n]) * MATRIX[row + n]
                now[step * 32 + band] = if (step and band and 1 == 1) -sum else sum
            }
        }

        val before = previous[channel]
        for (band in 0 until 32) {
            for (i in 0 until 18) {
                block[i] = before[i * 32 + band]
                block[i + 18] = now[i * 32 + band]
            }
            for (k in 0 until 18) {
                var sum = 0f
                for (i in 0 until 36) sum += block[i] * MDCT[k * 36 + i]
                spectrum[band * 18 + k] = sum
            }
        }
        System.arraycopy(now, 0, before, 0, GRANULE)

        // 消除相鄰頻帶之間的重疊
        for (band in 1 until 32) for (k in 0 until 8) {
            val upper = spectrum[band * 18 + k]
            val lower = spectrum[band * 18 - 1 - k]
            spectrum[band * 18 + k] = upper * ALIAS_CS[k] - lower * ALIAS_CA[k]
            spectrum[band * 18 - 1 - k] = upper * ALIAS_CA[k] + lower * ALIAS_CS[k]
        }
        for (i in usedLines until GRANULE) spectrum[i] = 0f
    }

    // ---- 頻譜轉成位元 ----

    /** 找出放得下 [budget] 個位元的最細刻度，再寫出去。 */
    private fun encodeGranule(budget: Int) {
        var loudest = 0f
        for (i in 0 until GRANULE) {
            val v = abs(spectrum[i])
            powered[i] = sqrt(v * sqrt(v))
            loudest = maxOf(loudest, powered[i])
        }
        var gain = 0
        var tooFine = -1
        var fits = 255
        while (fits - tooFine > 1) {
            gain = (fits + tooFine) / 2
            if (quantize(gain, loudest) && countBits() <= budget) fits = gain else tooFine = gain
        }
        if (gain != fits) quantize(fits, loudest)
        val length = countBits()

        header.put(length, 12)
        header.put(bigValues / 2, 9)
        header.put(fits, 8)
        header.put(0, if (version == 3) 4 else 9) // 不另外調整各頻帶
        header.put(0, 1)
        for (table in tables) header.put(table, 5)
        header.put(region0, 4)
        header.put(region1, 3)
        header.put(0, if (version == 3) 2 else 1)
        header.put(quadTable - 32, 1)

        var i = 0
        for (region in 0 until 3) {
            if (tables[region] != 0) writePairs(tables[region], i, regionEnd[region])
            i = regionEnd[region]
        }
        writeQuads()
    }

    private fun quantize(gain: Int, loudest: Float): Boolean {
        val scale = STEPS[gain]
        if (loudest * scale > MAX_QUANTIZED) return false
        for (i in 0 until GRANULE) quantized[i] = (powered[i] * scale + 0.4054f).toInt()
        return true
    }

    /** 把 [quantized] 分區並選好每一區的表，回傳總共需要的位元。 */
    private fun countBits(): Int {
        val q = quantized
        var end = GRANULE
        while (end > 0 && q[end - 1] == 0 && q[end - 2] == 0) end -= 2

        quads = 0
        var bitsA = 0
        var bitsB = 0
        val lengthsA = Mp3Tables.huffman[32]!!.lengths
        while (end >= 4) {
            val a = q[end - 4]
            val b = q[end - 3]
            val c = q[end - 2]
            val d = q[end - 1]
            if ((a or b or c or d) > 1) break
            bitsA += lengthsA[a + 2 * b + 4 * c + 8 * d] + a + b + c + d
            bitsB += 4 + a + b + c + d
            quads++
            end -= 4
        }
        bigValues = end
        quadTable = if (bitsA < bitsB) 32 else 33
        var bits = minOf(bitsA, bitsB)

        var count = 0
        while (bands[count] < end) count++
        region0 = REGION_0[count]
        while (region0 > 0 && bands[region0 + 1] > end) region0--
        region1 = REGION_1[count]
        while (region1 > 0 && bands[region0 + region1 + 2] > end) region1--
        regionEnd[0] = minOf(bands[region0 + 1], end)
        regionEnd[1] = minOf(bands[region0 + region1 + 2], end)
        regionEnd[2] = end
        var from = 0
        for (region in 0 until 3) {
            bits += chooseTable(region, from, regionEnd[region])
            from = regionEnd[region]
        }
        return bits
    }

    private fun chooseTable(region: Int, from: Int, to: Int): Int {
        val q = quantized
        var max = 0
        var signs = 0
        for (i in from until to) {
            if (q[i] > max) max = q[i]
            if (q[i] != 0) signs++
        }
        tables[region] = 0
        if (max == 0) return 0
        var best = Int.MAX_VALUE
        fun consider(table: Int) {
            val h = Mp3Tables.huffman[table]!!
            var bits = signs
            var i = from
            while (i < to) {
                val x = q[i]
                val y = q[i + 1]
                bits += h.lengths[minOf(x, 15) * h.width + minOf(y, 15)]
                if (h.linBits > 0) {
                    if (x > 14) bits += h.linBits
                    if (y > 14) bits += h.linBits
                }
                i += 2
            }
            if (bits < best) {
                best = bits
                tables[region] = table
            }
        }
        if (max > 15) {
            for (family in intArrayOf(16, 24)) {
                consider((family..family + 7).first { max - 15 < 1 shl Mp3Tables.huffman[it]!!.linBits })
            }
        } else for (table in SMALL_TABLES[max]) consider(table)
        return best
    }

    private fun writePairs(table: Int, from: Int, to: Int) {
        val h = Mp3Tables.huffman[table]!!
        for (i in from until to step 2) {
            val x = quantized[i]
            val y = quantized[i + 1]
            val index = minOf(x, 15) * h.width + minOf(y, 15)
            main.put(h.codes[index], h.lengths[index])
            writeRest(x, i, h.linBits)
            writeRest(y, i + 1, h.linBits)
        }
    }

    private fun writeRest(value: Int, line: Int, linBits: Int) {
        if (linBits > 0 && value > 14) main.put(value - 15, linBits)
        if (value != 0) main.put(if (spectrum[line] < 0) 1 else 0, 1)
    }

    private fun writeQuads() {
        val h = Mp3Tables.huffman[quadTable]!!
        for (i in bigValues until bigValues + quads * 4 step 4) {
            val index = quantized[i] + 2 * quantized[i + 1] + 4 * quantized[i + 2] + 8 * quantized[i + 3]
            main.put(h.codes[index], h.lengths[index])
            for (k in i until i + 4) writeRest(quantized[k], k, 0)
        }
    }

    // ---- 檔頭 ----

    private fun writeHeader(to: BitWriter, padded: Boolean) {
        to.put(0x7FF, 11)
        to.put(version, 2)
        to.put(1, 2) // Layer III
        to.put(1, 1)
        to.put(bitrateIndex, 4)
        to.put(rateIndex % 3, 2)
        to.put(if (padded) 1 else 0, 1)
        to.put(0, 1)
        to.put(if (channels == 2) 0 else 3, 2)
        to.put(0b000100, 6)
    }

    /** 最前面放一塊靜音，寫明長度和頭尾多出多少，播放器才能顯示正確時間並去掉多餘的靜音。 */
    private fun writeInfoBlock() {
        val w = BitWriter(blockBytes)
        writeHeader(w, false)
        while (w.bits < sideBytes * 8) w.put(0, 8)
        fun text(value: String) = value.forEach { w.put(it.code, 8) }
        val bytes = (blocks + 1) * blockBytes + blocks * blockRemainder / rate
        text("Info")
        w.put(0b111, 32) // 有塊數、總長和跳播表
        w.put(blocks.toInt(), 32)
        w.put(bytes.toInt(), 32)
        for (i in 0 until 100) w.put(i * 256 / 100, 8)
        text("Shine4.0 ")
        w.put(1, 8) // 固定位元率
        repeat(10) { w.put(0, 8) }
        w.put(minOf(kbps, 255), 8)
        w.put(ENCODER_DELAY, 12)
        w.put((blocks * framesPerBlock - ENCODER_DELAY - totalFrames).toInt(), 12)
        w.put(0, 32)
        w.put(bytes.toInt(), 32)
        w.put(0, 16)
        var crc = 0
        for (i in 0 until w.bits / 8) {
            crc = crc xor (w.bytes[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 == 1) (crc shr 1) xor 0xA001 else crc shr 1 }
        }
        w.put(crc, 16)
        out.write(w.bytes, 0, blockBytes)
    }

    private class BitWriter(size: Int) {
        val bytes = ByteArray(size)
        var bits = 0
            private set

        fun clear() {
            bytes.fill(0)
            bits = 0
        }

        fun put(value: Int, count: Int) {
            var left = count
            while (left > 0) {
                val room = 8 - (bits and 7)
                val n = minOf(room, left)
                val part = (value ushr (left - n)) and ((1 shl n) - 1)
                bytes[bits shr 3] = (bytes[bits shr 3].toInt() or (part shl (room - n))).toByte()
                bits += n
                left -= n
            }
        }
    }

    private companion object {
        const val GRANULE = 576
        const val HISTORY = 480
        const val ENCODER_DELAY = 528
        const val DECODER_DELAY = 529
        const val MAX_GRANULE_BITS = 4_095 // 長度欄位只有 12 位元
        const val MAX_QUANTIZED = 8_205f

        val RATES = intArrayOf(44_100, 48_000, 32_000, 22_050, 24_000, 16_000, 11_025, 12_000, 8_000)
        /** 各取樣率的頻帶邊界，順序和 [RATES] 相同。 */
        private val BANDS_16K =
            intArrayOf(0, 6, 12, 18, 24, 30, 36, 44, 54, 66, 80, 96, 116, 140, 168, 200, 238, 284, 336, 396, 464, 522, 576)
        val BANDS = arrayOf(
            intArrayOf(0, 4, 8, 12, 16, 20, 24, 30, 36, 44, 52, 62, 74, 90, 110, 134, 162, 196, 238, 288, 342, 418, 576),
            intArrayOf(0, 4, 8, 12, 16, 20, 24, 30, 36, 42, 50, 60, 72, 88, 106, 128, 156, 190, 230, 276, 330, 384, 576),
            intArrayOf(0, 4, 8, 12, 16, 20, 24, 30, 36, 44, 54, 66, 82, 102, 126, 156, 194, 240, 296, 364, 448, 550, 576),
            BANDS_16K,
            intArrayOf(0, 6, 12, 18, 24, 30, 36, 44, 54, 66, 80, 96, 114, 136, 162, 194, 232, 278, 332, 394, 464, 540, 576),
            BANDS_16K, BANDS_16K, BANDS_16K,
            intArrayOf(
                0, 12, 24, 36, 48, 60, 72, 88, 108, 132, 160, 192, 232, 280, 336, 400, 476, 566, 568, 570, 572, 574, 576,
            ),
        )
        /** 依用到幾個頻帶，決定前兩區各佔多少。 */
        val REGION_0 = intArrayOf(0, 0, 0, 0, 0, 0, 1, 1, 1, 2, 2, 2, 3, 3, 3, 4, 4, 4, 5, 5, 5, 6, 6)
        val REGION_1 = intArrayOf(0, 0, 0, 0, 0, 1, 1, 1, 2, 2, 3, 3, 4, 4, 4, 5, 5, 6, 6, 6, 7, 7, 7)
        /** 最大值是 n 時可以用的表。 */
        val SMALL_TABLES = Array(16) { max ->
            when {
                max <= 1 -> intArrayOf(1)
                max == 2 -> intArrayOf(2, 3)
                max == 3 -> intArrayOf(5, 6)
                max <= 5 -> intArrayOf(7, 8, 9)
                max <= 7 -> intArrayOf(10, 11, 12)
                else -> intArrayOf(13, 15)
            }
        }

        val WINDOW = FloatArray(512) { Mp3Tables.window[it] / 1e6f }
        val MATRIX = FloatArray(32 * 32) { cos((2 * (it / 32) + 1) * (it % 32) * PI / 64).toFloat() }
        val MDCT = FloatArray(18 * 36) {
            val k = it / 36
            val i = it % 36
            (sin(PI / 36 * (i + 0.5)) * cos(PI / 72 * (2 * i + 19) * (2 * k + 1)) / 9).toFloat()
        }
        private val ALIAS = doubleArrayOf(-0.6, -0.535, -0.33, -0.185, -0.095, -0.041, -0.0142, -0.0037)
        val ALIAS_CS = FloatArray(8) { (1 / sqrt(1 + ALIAS[it] * ALIAS[it])).toFloat() }
        val ALIAS_CA = FloatArray(8) { (ALIAS[it] / sqrt(1 + ALIAS[it] * ALIAS[it])).toFloat() }
        /** 刻度的 -3/4 次方。 */
        val STEPS = FloatArray(256) { 2.0.pow(-(it - 210) * 3 / 16.0).toFloat() }
    }
}
