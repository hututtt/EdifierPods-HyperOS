package dev.hyperears.hook

import android.view.View
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostTitleGuardTest {
    @Test
    fun hostReshowAfterEachModeSwitchNeedsCorrection() {
        // v0.5 device sequence: OFF (label fine) -> switch to TRANSPARENCY ->
        // host re-shows 噪声控制 over 抗风噪 -> ANC likewise. Every host
        // re-show must be caught, and alpha 0 alone must count as hidden
        // even while visibility is still VISIBLE between re-assertions.
        for (mode in listOf("OFF", "TRANSPARENCY", "ANC")) {
            assertTrue(
                mode,
                hostTitleNeedsCorrection(
                    replacesTitle = true,
                    visibility = View.VISIBLE,
                    alpha = 1f,
                ),
            )
            assertTrue(
                mode,
                hostTitleNeedsCorrection(
                    replacesTitle = true,
                    visibility = View.VISIBLE,
                    alpha = 0f,
                ),
            )
            assertFalse(
                mode,
                hostTitleNeedsCorrection(
                    replacesTitle = true,
                    visibility = View.INVISIBLE,
                    alpha = 0f,
                ),
            )
        }
    }

    @Test
    fun singleToggleCardsKeepHostTitle() {
        assertFalse(
            hostTitleNeedsCorrection(
                replacesTitle = false,
                visibility = View.VISIBLE,
                alpha = 1f,
            ),
        )
    }
}
