package com.buberlo.astraagent

import com.buberlo.astraagent.service.awakeNotificationText
import com.buberlo.astraagent.ui.fullScreenIntentBannerState
import com.buberlo.astraagent.ui.showFullScreenIntentWarning
import org.junit.Assert.*
import org.junit.Test

class FullScreenIntentTest {
    @Test
    fun grantedShowsMutedConfirmation() {
        val state = fullScreenIntentBannerState(granted = true)
        assertFalse(state.warning)
        assertEquals("Enabled", state.statusPill)
        assertEquals("Enabled", state.buttonLabel)
        assertFalse(state.buttonEnabled)
    }

    @Test
    fun missingExplainsImpactAndOffersSettings() {
        val state = fullScreenIntentBannerState(granted = false)
        assertTrue(state.warning)
        assertNull(state.statusPill)
        assertEquals("Allow", state.buttonLabel)
        assertTrue(state.buttonEnabled)
        assertTrue(state.subtitle.contains("lock screen"))
        assertTrue(state.subtitle.contains("slow inference"))
    }

    @Test
    fun dashboardOnlyWarnsWhenKeepAwakeNeedsAccess() {
        assertTrue(showFullScreenIntentWarning(keepScreenAwake = true, granted = false))
        assertFalse(showFullScreenIntentWarning(keepScreenAwake = true, granted = true))
        assertFalse(showFullScreenIntentWarning(keepScreenAwake = false, granted = false))
        assertFalse(showFullScreenIntentWarning(keepScreenAwake = false, granted = true))
    }

    @Test
    fun notificationExplainsManualActionWhenAccessIsMissing() {
        assertEquals("Tap to keep the screen dim and awake.", awakeNotificationText(true))
        assertEquals(
            "Full-screen intent not allowed: tap Keep awake to open the dim screen",
            awakeNotificationText(false),
        )
    }
}
