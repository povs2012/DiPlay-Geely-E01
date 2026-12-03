package com.shilapi.xcertplay.network

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The head unit's own Bluetooth radio, through the vendor service that owns it.
 *
 * com.nforetek.bt's NfServiceBluetooth answers for the adapter - its power state, its switch and the
 * name it broadcasts - all through its own stub reached via a package-context classloader. Nothing here
 * knows about sessions or phones; this is only the radio seen from the outside.
 */
internal class CarBluetoothRadio(
    context: Context,
    private val onDiagnostic: (String) -> Unit,
) : Closeable {

    private val appContext: Context = context.applicationContext

    /** Loads the vendor service's own stub class; null when the package is not on this head unit. */
    private val loader: ClassLoader? = try {
        appContext.createPackageContext(PACKAGE, CONTEXT_FLAGS).classLoader
    } catch (_: Throwable) {
        null
    }

    private val connection = AdapterConnection()
    private var bound = false

    private inner class AdapterConnection : ServiceConnection {
        @Volatile
        var binder: Any? = null
            private set

        private val latch = CountDownLatch(1)

        fun await(millis: Long) {
            latch.await(millis, TimeUnit.MILLISECONDS)
        }

        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            try {
                val descriptor = binder?.let {
                    try {
                        it.interfaceDescriptor
                    } catch (_: Throwable) {
                        null
                    }
                }
                if (descriptor == null || loader == null) {
                    onDiagnostic("car bluetooth: descriptor=${descriptor ?: "none"} loader=${loader != null}")
                } else {
                    this.binder = loader.loadClass(descriptor + "\$Stub")
                        .getMethod("asInterface", IBinder::class.java)
                        .invoke(null, binder)
                }
            } catch (t: Throwable) {
                onDiagnostic("car bluetooth: the vendor stub could not be resolved: ${t.javaClass.simpleName}")
                this.binder = null
            } finally {
                latch.countDown()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            latch.countDown()
        }
    }

    /**
     * The bound adapter stub, binding once and waiting up to three seconds for it to answer.
     */
    fun adapter(): Any? {
        if (!bound) {
            try {
                appContext.bindService(
                    Intent().setComponent(ComponentName(PACKAGE, SERVICE_CLASS)),
                    connection,
                    Context.BIND_AUTO_CREATE,
                )
            } catch (_: Throwable) {
            }
            bound = true
        }
        connection.await(BIND_BUDGET_MILLIS)
        return connection.binder
    }

    /**
     * Switches the radio on when its state says off.
     *
     * State 300 is the vendor's "on"; anything else readable is left alone and said so, because a radio
     * mid-restart or mid-scan answers differently and flipping the switch then would fight its own stack.
     */
    fun ensureRadioOn() {
        val adapter = adapter()
        if (adapter == null) {
            onDiagnostic("car bluetooth: the vendor service did not answer")
            return
        }
        val state = btState(adapter)
        if (state == null || state != STATE_ON) {
            onDiagnostic("car bluetooth: left alone, state=${state ?: "unreadable"}")
            return
        }
        val setter = adapter.javaClass.methods.firstOrNull {
            it.name == "setBtEnable" &&
                it.parameterTypes.size == 1 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }
        var answerText = "no method"
        if (setter != null) {
            val returned = try {
                setter.invoke(adapter, java.lang.Boolean.TRUE)
            } catch (_: Throwable) {
                null
            }
            if (returned is Boolean) answerText = returned.toString()
        }
        val stateNow = btState(adapter)
        onDiagnostic(
            "car bluetooth: state was 300, setBtEnable(true)=" +
                "$answerText, state now=${stateNow ?: "unreadable"}",
        )
    }

    /**
     * The name the radio broadcasts, or null when it cannot be read.
     *
     * Read at the moment the iAP2 identification exchange is about to happen rather than kept: the
     * driver can rename the radio, and Apple's 18.4 wants the name the phone heard in the inquiry.
     */
    fun localName(): String? {
        val adapter = adapter()
        if (adapter == null) {
            onDiagnostic("car bluetooth: the vendor service did not answer")
            return null
        }
        var name: String? = null
        val getter = adapter.javaClass.methods.firstOrNull {
            it.name == "getBtLocalName" && it.parameterTypes.isEmpty()
        }
        if (getter != null) {
            val returned = try {
                getter.invoke(adapter)
            } catch (_: Throwable) {
                null
            }
            val text = returned as? String
            if (!text.isNullOrBlank()) name = text
        }
        onDiagnostic("car bluetooth: local name=${name ?: "unreadable"}")
        return name
    }

    override fun close() {
        if (bound) {
            bound = false
            try {
                appContext.unbindService(connection)
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        private const val PACKAGE = "com.nforetek.bt"
        private const val SERVICE_CLASS = "com.nforetek.bt.service.NfServiceBluetooth"
        private const val CONTEXT_FLAGS =
            Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY
        private const val BIND_BUDGET_MILLIS = 3000L

        /** The vendor's power state for "on". */
        private const val STATE_ON = 300

        /** The adapter's power state through getBtState(), or null when it cannot be read. */
        private fun btState(adapter: Any): Int? {
            val getter = adapter.javaClass.methods.firstOrNull {
                it.name == "getBtState" && it.parameterTypes.isEmpty()
            } ?: return null
            val returned = try {
                getter.invoke(adapter)
            } catch (_: Throwable) {
                null
            } ?: return null
            return (returned as? Number)?.toInt()
        }
    }
}
