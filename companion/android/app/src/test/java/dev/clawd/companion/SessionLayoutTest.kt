package dev.clawd.companion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionLayoutTest {
    @Test fun phonesAndNarrowSplitScreenKeepOnePane() {
        for (width in listOf(0, 320, 390, 600, 760, 839)) assertFalse(useSessionPanes(width))
    }

    @Test fun availableWidthControlsEachResizeIndependently() {
        assertTrue(useSessionPanes(840))
        assertTrue(useSessionPanes(960))
        assertFalse(useSessionPanes(960 - 121))
        assertTrue(useSessionPanes(960 - 120))
    }
}
