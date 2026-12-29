package app.musictrimmer

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class SongsTest {
    private fun song(title: String, folder: String, added: Long, opened: Long = 0, detail: String = "約 3 分鐘") =
        Song(title, title, detail, folder, folderName(folder, false), added, opened)

    private val songs = listOf(
        song("望春風", "Music/", added = 10, opened = 50),
        song("Moon River", "Download/", added = 40),
        song("雨夜花", "Music/老歌/", added = 30, detail = "鄧麗君，約 3 分鐘"),
        song("四季紅", "Music/", added = 5),
    )

    @Test fun recentUsesTheLaterOfAddedAndOpened() =
        assertEquals(listOf("望春風", "Moon River", "雨夜花", "四季紅"), songs.byRecent().map { it.title })

    @Test fun foldersAreGroupedWithExamples() {
        val folders = songs.folders()
        assertEquals(listOf("音樂", "下載", "老歌"), folders.map { it.name })
        assertEquals("2 首：望春風、四季紅", folders[0].detail)
    }

    @Test fun searchMatchesPartOfTitleOrArtistInAnyCase() {
        assertEquals(listOf("Moon River"), songs.matching(" river ").map { it.title })
        assertEquals(listOf("雨夜花"), songs.matching("麗君").map { it.title })
        assertEquals(4, songs.matching("").size)
        assertEquals(0, songs.matching("沒有這首").size)
    }

    @Test fun folderNamesAreFriendly() {
        assertEquals("剪好的音樂", folderName("Music/音樂裁剪/", false))
        assertEquals("下載（記憶卡）", folderName("Download/", true))
        assertEquals("LINE", folderName("Music/LINE/", false))
    }

    @Test fun daysFollowTheCalendarNotTwentyFourHours() {
        fun at(day: Int, hour: Int) = Calendar.getInstance().apply { clear(); set(2026, 11, day, hour, 0) }.timeInMillis
        assertEquals("今天", dayName(at(29, 1), at(29, 23)))
        assertEquals("昨天", dayName(at(28, 23), at(29, 1)))
        assertEquals("9 天前", dayName(at(20, 12), at(29, 9)))
        assertEquals("今天", dayName(at(30, 1), at(29, 9))) // 手機時間被往回調
    }
}
