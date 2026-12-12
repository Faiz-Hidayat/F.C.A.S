package id.fcas.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelGeometryTest {
    private val safe = PanelGeometry.Area(8, 56, 701, 1490)

    @Test
    fun dockFitsBelowTheBoard() {
        val compact = PanelGeometry.place(safe, 348, 415, 72, 460, true, true, 0, 0, 1190)
        assertEquals(1490, compact.y + compact.height)
        assertEquals(1190, compact.y)
        assertEquals(300, compact.height)
        assertEquals(348, compact.width)
    }

    @Test
    fun dockWidthAndHeightCanChangeIndependently() {
        val original = PanelGeometry.place(safe, 348, 415, 72, 460, true, true, 0, 0)
        val narrow = PanelGeometry.place(safe, 284, 415, 72, 460, true, true, 0, 0)
        val shorter = PanelGeometry.place(safe, 348, 302, 72, 460, true, true, 0, 0)
        assertTrue(narrow.width < original.width)
        assertEquals(original.height, narrow.height)
        assertTrue(shorter.height < original.height)
        assertEquals(original.width, shorter.width)
        assertEquals(original.y + original.height, shorter.y + shorter.height)
    }

    @Test
    fun dockShrinksInAShortGap() {
        val fit = PanelGeometry.place(safe, 348, 415, 72, 460, true, true, 0, 0, 1400)
        assertEquals(90, fit.height)
        assertEquals(1400, fit.y)
    }

    @Test
    fun aFullScreenCaptureUsesPhysicalCoordinatesBeforeDocking() {
        val screen = PanelGeometry.Area(0, 0, 709, 1536)
        val bottom = PanelGeometry.boardBottom(984, 665, 1440, screen, safe)
        assertEquals(1050, bottom)
        val panel = PanelGeometry.place(safe, 348, 480, 72, 460, true, true, 0, 0, bottom)
        assertTrue(panel.y >= checkNotNull(bottom))
    }

    @Test
    fun draggingAndCollapsingKeepsTheWindowInsideItsInsets() {
        val strip = PanelGeometry.place(safe, 520, 415, 72, 460, false, false, -50, 2000)
        assertEquals(safe.left, strip.x)
        assertEquals(1490 - 72, strip.y)
        assertEquals(460, strip.width)
    }
}
