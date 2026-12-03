package com.shilapi.xcertplay.carhop

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import com.shilapi.xcertplay.DiagLog
import com.shilapi.xcertplay.network.CarBluetoothRadio
import com.shilapi.xcertplay.network.EcarxConnectedIphoneLookup
import com.shilapi.xcertplay.shared.R
import com.shilapi.xcertplay.system.GocSppPresence
import com.shilapi.xcertplay.transport.GocIap2BluetoothLink
import com.shilapi.xcertplay.transport.Iap2BluetoothLink

/**
 * The Geely E01 hop, after the firmware moved out of the app's hands.
 *
 * The head unit's gocsdk is this build's candidate - swapped in once over adb, permanent across
 * reboots - so there is nothing left for an app to take over or restore: no root transactions, no
 * hijack watcher, no firmware card. What remains is exactly the part a CarPlay session needs and
 * nothing more: whether the SPP listener is up, which phones the head unit's own stack reports, and
 * the iAP2 link to the chosen one.
 */
internal class VendorCarHop : CarBluetoothTransportHop {

    override fun applies(context: Context): Boolean {
        val ecarx = try {
            val info = context.packageManager.getApplicationInfo(ECARX_PACKAGE, 0)
            info.enabled && (info.flags and SYSTEM_APP_FLAGS) != 0
        } catch (_: Throwable) {
            false
        }
        val model = Build.MODEL ?: ""
        val device = Build.DEVICE ?: ""
        return model.equals(MODEL_E01, ignoreCase = true) &&
            device.equals(DEVICE_FS11GQJ, ignoreCase = true) &&
            ecarx
    }

    /** A session could start whenever something on the head unit holds the SPP socket open. */
    override fun ready(context: Context): Boolean = GocSppPresence.isListening()

    override fun onAppStart(context: Context) {
        // The firmware is permanent; there is nothing for an app start to put in place.
        DiagLog.i(TAG, "app-start; gocsdk is the candidate firmware, nothing to do")
    }

    override fun ensureRadioOn(context: Context) {
        CarBluetoothRadio(context, ::diagnostic).use { it.ensureRadioOn() }
    }

    override fun localName(context: Context): String? =
        CarBluetoothRadio(context, ::diagnostic).use { it.localName() }

    override fun connectedPhones(context: Context): List<CarBluetoothPhone> =
        EcarxConnectedIphoneLookup(context, ::diagnostic).use { it.connectedPhones() }

    override fun note(context: Context): String? = context.getString(R.string.firmware_note)

    /** One line for the connection page; a file scan, not a round trip. */
    override fun status(context: Context): String? =
        context.getString(
            if (GocSppPresence.isListening()) R.string.firmware_status_spp else R.string.firmware_status_idle,
        )

    /** No card: with the firmware permanent there is nothing this app can do to the head unit. */
    override fun maintenance(context: Context): CarBluetoothMaintenance? = null

    override fun performMaintenance(context: Context, id: String): String =
        context.getString(R.string.firmware_result_unknown_action, id)

    override fun busy(context: Context): Boolean = false

    override fun idleAfterSession(context: Context) {
        // gocsdk keeps its listener for the next session; nothing to hand back.
    }

    override fun link(
        context: Context,
        configuredAddress: String?,
        localAddress: String?,
        onDiagnostic: (String) -> Unit,
    ): Iap2BluetoothLink =
        GocIap2BluetoothLink(context, configuredAddress, localAddress, onDiagnostic)

    private fun diagnostic(message: String) {
        DiagLog.d(TAG, message)
    }

    private companion object {
        private const val TAG = "DiPlay-CarHop"
        private const val ECARX_PACKAGE = "ecarx.bluetooth.service"
        private const val MODEL_E01 = "E01"
        private const val DEVICE_FS11GQJ = "FS11GQJ"
        private const val SYSTEM_APP_FLAGS =
            ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
    }
}
