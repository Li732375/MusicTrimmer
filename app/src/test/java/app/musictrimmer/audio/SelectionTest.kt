package app.musictrimmer.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionTest {
    private val s = Selection(20_000, 60_000, 180_000)

    @Test fun startCannotPassEnd() = assertEquals(59_000, s.moveStart(90_000).startMs)
    @Test fun startCannotGoBelowZero() = assertEquals(0, s.moveStart(-5_000).startMs)
    @Test fun endCannotPassStart() = assertEquals(21_000, s.moveEnd(0).endMs)
    @Test fun endCannotPassSong() = assertEquals(180_000, s.moveEnd(999_000).endMs)

    @Test fun placingStartAfterEndExtendsToSongEnd() =
        assertEquals(Selection(100_000, 180_000, 180_000), s.placeStart(100_000))

    @Test fun placingEndBeforeStartRestartsFromZero() =
        assertEquals(Selection(0, 10_000, 180_000), s.placeEnd(10_000))

    @Test fun placingAtExtremesKeepsMinimumLength() {
        assertEquals(1_000, s.placeStart(180_000).lengthMs)
        assertEquals(1_000, s.placeEnd(0).lengthMs)
    }

    @Test fun times() {
        assertEquals("0:00.0", formatTime(0))
        assertEquals("1:05.3", formatTime(65_399))
        assertEquals("1:02:05.0", formatTime(3_725_000))
        assertEquals("1 分 5 秒", spokenLength(65_000))
        assertEquals("1 分鐘", spokenLength(59_700))
    }

    @Test fun fileNames() {
        assertEquals("a b", safeFileName(" a/b "))
        assertEquals("我的音樂", safeFileName(" ?? "))
        assertEquals("望春風", safeFileName("望春風"))
        assertEquals("gpj.exe", safeFileName("\u202Egpj.exe"))
        assertEquals("a" + "🎵".repeat(29), safeFileName("a" + "🎵".repeat(40)))
    }
}
