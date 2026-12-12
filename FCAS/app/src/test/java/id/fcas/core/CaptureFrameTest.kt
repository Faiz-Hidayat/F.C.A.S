package id.fcas.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureFrameTest {
    @Test
    fun findsBlackInteriorEvenWithVisibleSystemBars() {
        assertTrue(isBlackFrame(100, 200) { _, y ->
            if (y < 12 || y > 188) 0xffffff else 0xff070606.toInt()
        })
    }

    @Test
    fun seesADarkThemeWithVisibleSquares() {
        assertFalse(isBlackFrame(100, 200) { x, y ->
            if (y in 50..150 && (x / 10 + y / 10) % 2 == 0) 0x191a19 else 0x070606
        })
    }
}
