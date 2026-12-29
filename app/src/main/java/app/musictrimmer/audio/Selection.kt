package app.musictrimmer.audio

import java.util.Locale

/** 使用者選取的段落。所有修改都會維持 0 <= start、end <= total，且長度至少 [MIN_MS]。 */
data class Selection(val startMs: Long, val endMs: Long, val totalMs: Long) {

    val lengthMs get() = endMs - startMs

    /** 移動開始點，最多移到結束點前 [MIN_MS]。 */
    fun moveStart(ms: Long) = copy(startMs = ms.coerceIn(0, endMs - MIN_MS))

    /** 移動結束點，最少在開始點後 [MIN_MS]。 */
    fun moveEnd(ms: Long) = copy(endMs = ms.coerceIn(startMs + MIN_MS, totalMs))

    /** 直接指定開始點；若超過目前的結束點，結束點改成歌曲結尾。 */
    fun placeStart(ms: Long): Selection {
        val start = ms.coerceIn(0, totalMs - MIN_MS)
        return copy(startMs = start, endMs = if (endMs < start + MIN_MS) totalMs else endMs)
    }

    /** 直接指定結束點；若早於目前的開始點，開始點改成歌曲開頭。 */
    fun placeEnd(ms: Long): Selection {
        val end = ms.coerceIn(MIN_MS, totalMs)
        return copy(startMs = if (startMs > end - MIN_MS) 0 else startMs, endMs = end)
    }

    companion object {
        const val MIN_MS = 1_000L
        fun whole(totalMs: Long) = Selection(0, totalMs, totalMs)
    }
}

/** 例如 1:05.3；超過一小時為 1:02:05.3。 */
fun formatTime(ms: Long): String {
    val tenths = ms / 100 % 10
    val s = ms / 1000 % 60
    val m = ms / 60_000 % 60
    val h = ms / 3_600_000
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d.%d", h, m, s, tenths)
    else String.format(Locale.ROOT, "%d:%02d.%d", m, s, tenths)
}

/** 口語化的長度，例如「1 分 5 秒」。 */
fun spokenLength(ms: Long): String {
    val totalSeconds = (ms + 500) / 1000
    val m = totalSeconds / 60
    val s = totalSeconds % 60
    return when {
        m == 0L -> "$s 秒"
        s == 0L -> "$m 分鐘"
        else -> "$m 分 $s 秒"
    }
}

/** 去掉檔名不能用的字元，和會把文字反過來、用來偽裝檔名的隱形字元；空白時給預設名稱。 */
fun safeFileName(raw: String): String =
    raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
        .replace(Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]"), "")
        .trim().trimStart('.').take(60).dropLastWhile { it.isHighSurrogate() }.trim() // 不留半個表情符號
        .ifEmpty { "我的音樂" }
