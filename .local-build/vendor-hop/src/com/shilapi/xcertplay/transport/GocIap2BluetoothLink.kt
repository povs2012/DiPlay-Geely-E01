package com.shilapi.xcertplay.transport

import android.content.Context
import com.shilapi.xcertplay.carhop.CarBluetoothPhone
import com.shilapi.xcertplay.network.EcarxConnectedIphoneLookup
import com.shilapi.xcertplay.system.GocSppPresence
import java.io.IOException

/**
 * The car-radio iAP2 hop: gocsdk's SPP socket bridged to whichever iPhone the head unit's own
 * Bluetooth stack reports connected.
 *
 * The radio belongs to the car, so nothing here pairs or scans; it asks the vendor services who is
 * connected, makes sure a hijack is holding the SPP listener, and hands gocsdk the chosen phone's
 * address as the first bytes of the stream.
 */
internal class GocIap2BluetoothLink(
    private val appContext: Context,
    private val configuredAddress: String?,
    override val localAddress: String?,
    private val onDiagnostic: (String) -> Unit,
) : Iap2BluetoothLink {

    /** The car's radio name is not reachable through gocsdk; null is one of the allowed answers. */
    override val localName: String?
        get() = null

    private var selectedPhone: CarBluetoothPhone? = null

    override fun target(): PairedTarget? {
        val phone = pickTarget() ?: return null
        selectedPhone = phone
        return PairedTarget(name = phone.name, address = phone.address)
    }

    override fun open(): BlockingDuplexByteStream {
        val phone = selectedPhone ?: pickTarget() ?: throw IOException(
            "No iPhone is connected to the car Bluetooth; connect one and retry",
        )
        // Manual mode: never start a hijack from here. If the listener is not up, say what to do
        // rather than silently taking over the daemon behind the driver's back.
        if (!GocSppPresence.isListening()) {
            throw IOException(
                "GOC SPP is not listening - open DiPlay's firmware card and run the bluetooth replace first",
            )
        }
        return GocSppTransport.connect(phone.address)
    }

    override fun idleAfterSession() {
        // gocsdk keeps its listener for the next session; nothing to hand back.
    }

    /**
     * The iPhone to open the iAP2 channel to.
     *
     * With no address saved, one connected phone is taken as the answer and two are a question for the
     * driver. With one saved, it wins when present; a single other phone is adopted with a word said,
     * and anything else refuses rather than guess.
     */
    private fun pickTarget(): CarBluetoothPhone? {
        val deadline = System.currentTimeMillis() + TARGET_POLL_BUDGET_MILLIS
        var phones = phonesSnapshot()
        while (phones.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(TARGET_POLL_INTERVAL_MILLIS)
            phones = phonesSnapshot()
        }
        val configured = configuredAddress
        if (configured == null) {
            if (phones.isEmpty()) return null
            if (phones.size <= 1) return phones.first()
            throw IOException("Multiple connected iPhones")
        }
        val match = phones.firstOrNull { it.address.equals(configured, ignoreCase = true) }
        if (match != null) return match
        when {
            phones.isEmpty() -> {
                onDiagnostic("iap2 target: the car reported no phone at all")
                throw IOException("No iPhone is connected to the car's Bluetooth. Connect one and try again.")
            }
            phones.size == 1 -> {
                onDiagnostic(
                    "iap2 target: the car reports one phone and it is not the one DiPlay saved; using the car's",
                )
                return phones.first()
            }
            else -> {
                onDiagnostic(
                    "iap2 target: the configured phone is not among the ${phones.size} the car reports connected",
                )
                throw IOException("The selected iPhone is no longer paired. Choose it again in DiPlay.")
            }
        }
    }

    /** One poll of the head unit's own connected-phone list, each with its own service bindings. */
    private fun phonesSnapshot(): List<CarBluetoothPhone> =
        EcarxConnectedIphoneLookup(appContext, onDiagnostic).use { lookup ->
            lookup.connectedPhones()
        }

    companion object {
        private const val TARGET_POLL_BUDGET_MILLIS = 15_000L
        private const val TARGET_POLL_INTERVAL_MILLIS = 1_000L
    }
}
