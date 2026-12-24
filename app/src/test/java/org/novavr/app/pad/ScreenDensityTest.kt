package org.novavr.app.pad

import org.junit.Assert.assertEquals
import org.junit.Test
import org.novavr.cardboard.ScreenDensity

class ScreenDensityTest {
    @Test fun `Fairphone 5 uses its real density`() {
        assertEquals(459f, ScreenDensity.correct(320.5f, "FP5"), 0f)
        // 2700 px at that density is the panel's real 149 mm.
        assertEquals(149.4f, 2700 / ScreenDensity.correct(320.5f, "FP5") * 25.4f, 0.1f)
    }

    @Test fun `other phones keep the reported value`() =
        assertEquals(401.5f, ScreenDensity.correct(401.5f, "other"), 0f)
}
