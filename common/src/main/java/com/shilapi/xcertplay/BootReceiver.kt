package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.shilapi.xcertplay.network.CarHotspotController
import com.shilapi.xcertplay.network.CarHotspotStatus
import com.shilapi.xcertplay.orchestration.ManualHotspotValidation
import com.shilapi.xcertplay.transport.WirelessHotspotMode

/** Starts the CarPlay host after boot when the user has enabled the startup option. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (AirPlayPersistence.loadAutoStartOnBoot(context)) {
            val launch = Intent(context, DiPlayActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
                // Ported legacy automation: boot goes straight into the projection wait instead of
                // stopping at the home page, so getting in the car needs no taps. The gates the
                // connect button applies still run, on the receiving side.
                putExtra(DiPlayActivity.EXTRA_AUTO_OPEN_PROJECTION, true)
            }
            try {
                context.startActivity(launch)
            } catch (error: RuntimeException) {
                Log.w(TAG, "Boot auto-start could not launch DiPlayActivity", error)
            }
        }
        healHotspotIfOptedIn(context)
    }

    /**
     * Ported legacy #315 follow-up: boot-time hotspot self-healing.
     *
     * Some head units never bring their own hotspot up after boot, so the phone has no AP to join
     * and wireless CarPlay cannot start until the driver opens system settings by hand. When the
     * driver has opted into automatic hotspot startup (the auto-hotspot switch, wireless chosen,
     * manual mode, valid saved credentials; there is no session at boot), bring the AP up here,
     * independent of whether the UI auto-launches. The enable call blocks (up to the boot budget)
     * so it runs on a worker thread behind goAsync; failures only log — the per-connection path in
     * [CarPlayController] remains the fallback, and nothing is ever prompted for at boot.
     */
    private fun healHotspotIfOptedIn(context: Context) {
        if (!bootHealWanted(
                autoHotspot = AirPlayPersistence.loadAutoCarHotspot(context),
                wireless = AirPlayPersistence.loadWirelessEnabled(context),
                mode = AirPlayPersistence.loadWirelessHotspotMode(context),
                credentialsValid = ManualHotspotValidation.error(
                    AirPlayPersistence.loadManualHotspotSsid(context),
                    AirPlayPersistence.loadManualHotspotPassphrase(context),
                ) == null,
            )
        ) {
            return
        }
        if (CarHotspotStatus.isEnabled(context) == true) {
            Log.i(TAG, "Boot hotspot self-heal: hotspot already on, nothing to do")
            return
        }
        val pending = goAsync()
        Thread({
            try {
                val result = CarHotspotController(context).ensureEnabled(
                    BOOT_HOTSPOT_READY_MILLIS,
                    stillCurrent = { AirPlayPersistence.loadAutoCarHotspot(context) },
                )
                Log.i(TAG, "Boot hotspot self-heal finished: $result")
            } catch (error: Throwable) {
                Log.w(TAG, "Boot hotspot self-heal failed", error)
            } finally {
                pending.finish()
            }
        }, "boot-hotspot-heal").start()
    }

    private companion object {
        const val TAG = "xcertplay-boot"

        /** Legacy's boot hotspot budget: some firmware takes a while to bring the AP up. */
        const val BOOT_HOTSPOT_READY_MILLIS = 60_000L
    }
}

/**
 * Whether boot-time hotspot self-healing should run.
 *
 * The same gate as legacy [com.shilapi.xcertplay.network.CarHotspotSettings.shouldEnable], with this
 * fork's persistence: the driver opted into automatic hotspot startup, wireless is the chosen route,
 * manual mode is what can be brought up unattended, and the saved credentials would be accepted.
 */
internal fun bootHealWanted(
    autoHotspot: Boolean,
    wireless: Boolean,
    mode: WirelessHotspotMode,
    credentialsValid: Boolean,
): Boolean = autoHotspot && wireless && mode == WirelessHotspotMode.MANUAL && credentialsValid
