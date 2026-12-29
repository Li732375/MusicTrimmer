package app.musictrimmer

import app.musictrimmer.audio.ClipExporter
import java.util.Calendar

/** 三種找歌的方式。 */
enum class SongView(val label: String) { RECENT("最近"), FOLDER("資料夾"), TITLE("歌名") }

/** [folder] 是分辨資料夾用的路徑，[folderName] 才是給人看的；時間都是毫秒，沒打開過是 0。 */
class Song(
    val uri: String,
    val title: String,
    val detail: String,
    val folder: String,
    val folderName: String,
    val addedAt: Long,
    val openedAt: Long,
) {
    val recentAt get() = maxOf(addedAt, openedAt)

    fun recentDetail(now: Long) =
        dayName(recentAt, now) + (if (openedAt >= addedAt) "打開過" else "加入") + "，" + detail
}

class Folder(val key: String, val name: String, val songs: List<Song>) {
    /** 附上幾首歌名，光看資料夾名稱想不起來時可以參考。 */
    val detail get() = "${songs.size} 首：" + songs.take(2).joinToString("、") { it.title } + if (songs.size > 2) "…" else ""
}

fun List<Song>.byRecent() = sortedByDescending { it.recentAt }

/** 最近用到的資料夾在前面，裡面的歌也是。 */
fun List<Song>.folders() = byRecent().groupBy { it.folder }.map { (key, songs) -> Folder(key, songs[0].folderName, songs) }

/** 歌名或歌手裡有 [words] 的歌。 */
fun List<Song>.matching(words: String) = words.trim().let { w ->
    filter { it.title.contains(w, ignoreCase = true) || it.detail.contains(w, ignoreCase = true) }
}

/** [path] 像是 `Music/音樂裁剪/`。 */
fun folderName(path: String, onCard: Boolean): String {
    val name = when (val trimmed = path.trim('/')) {
        "" -> "沒有放進資料夾的歌"
        "Download" -> "下載"
        "Music" -> "音樂"
        "Recordings" -> "錄音"
        "Music/${ClipExporter.FOLDER}" -> "剪好的音樂"
        else -> trimmed.substringAfterLast('/')
    }
    return if (onCard) "$name（記憶卡）" else name
}

fun dayName(time: Long, now: Long): String {
    fun midnight(ms: Long) = Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val days = (midnight(now) - midnight(time) + DAY / 2) / DAY // 加半天，日光節約時間才不會差一天
    return when {
        days <= 0 -> "今天"
        days == 1L -> "昨天"
        days < 30 -> "$days 天前"
        days < 365 -> "${days / 30} 個月前"
        else -> "${days / 365} 年前"
    }
}

private const val DAY = 24 * 60 * 60 * 1000L
