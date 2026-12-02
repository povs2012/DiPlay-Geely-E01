package com.shilapi.xcertplay

import com.shilapi.xcertplay.transport.WirelessHotspotMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The boot-time hotspot self-heal gate (ported legacy #315 follow-up).
 *
 * Turning the car's hotspot on spends the driver's Wi-Fi — and on this head unit their ADB over it —
 * so the gate must refuse everything the driver has not explicitly opted into.
 */
class BootHealGateTest {
    @Test fun healsOnlyWithEveryConditionMet() {
        assertTrue(
            bootHealWanted(
                autoHotspot = true,
                wireless = true,
                mode = WirelessHotspotMode.MANUAL,
                credentialsValid = true,
            ),
        )
    }

    @Test fun refusesWhenAnyConditionIsMissing() {
        assertFalse(
            bootHealWanted(false, true, WirelessHotspotMode.MANUAL, true),
        )
        assertFalse(
            bootHealWanted(true, false, WirelessHotspotMode.MANUAL, true),
        )
        assertFalse(
            bootHealWanted(true, true, WirelessHotspotMode.EXISTING_WIFI, true),
        )
        assertFalse(
            bootHealWanted(true, true, WirelessHotspotMode.MANUAL, false),
        )
    }
}
