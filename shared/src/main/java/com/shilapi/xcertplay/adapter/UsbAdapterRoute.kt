package com.shilapi.xcertplay.adapter

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.shilapi.xcertplay.transport.AdapterBluetoothHost
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import com.shilapi.xcertplay.transport.IAP2_IPHONE_UUID
import com.shilapi.xcertplay.transport.PairedTarget
import com.shilapi.xcertplay.transport.adapter.AdapterPage
import com.shilapi.xcertplay.transport.adapter.AdapterRoute
import com.shilapi.xcertplay.transport.adapter.WirelessAdapterStatus
import com.shilapi.xcertplay.usbbt.UsbBtBluetoothAdapter
import com.shilapi.xcertplay.usbbt.UsbBtPairingAgent
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runtime AdapterRoute bridge loaded by [com.shilapi.xcertplay.transport.adapter.AdapterRoutes].
 * Connects DiPlay's external Bluetooth radio flow to the userspace [UsbBtBluetoothAdapter] stack.
 */
class UsbAdapterRoute : AdapterRoute {

    override fun present(context: Context): Boolean =
        getOrCreateAdapter(context).isSupported()

    override fun page(
        context: Context,
        onStatus: (WirelessAdapterStatus) -> Unit,
        onLine: (String) -> Unit,
    ): AdapterPage = UsbAdapterPage(
        appContext = context.applicationContext,
        adapter = getOrCreateAdapter(context),
        onStatus = onStatus,
        onLine = onLine,
    )

    override fun drainDiagnostics(): List<String> {
        val out = mutableListOf<String>()
        while (true) {
            val line = preSessionLogs.poll() ?: break
            out += line
        }
        return out
    }

    private class UsbAdapterPage(
        private val appContext: Context,
        private val adapter: UsbBtBluetoothAdapter,
        private val onStatus: (WirelessAdapterStatus) -> Unit,
        private val onLine: (String) -> Unit,
    ) : AdapterPage {

        private val mainHandler = Handler(Looper.getMainLooper())
        private val starting = AtomicBoolean(false)
        private val closed = AtomicBoolean(false)
        @Volatile private var coldBootAttempts = 0

        private val adapterHost = object : AdapterBluetoothHost {
            override val localAddress: String?
                get() = adapter.localAddress(appContext)

            override val localName: String
                get() = "DiPlay"

            override fun start(discoverable: Boolean): Boolean =
                adapter.enable()

            override fun setDiscoverable(enabled: Boolean): Boolean =
                adapter.isEnabled()

            override fun idleAfterSession() {
                runCatching { adapter.releaseForWirelessHandoffStandby() }
            }

            override fun resumeDiscovery() {
                // Standby mode keeps scan active for fast reconnect.
            }

            override fun pairedTarget(): PairedTarget? {
                val connected = adapter.getConnectedDevice()
                if (connected != null) {
                    return PairedTarget(name = connected.name, address = connected.address)
                }
                val paired = adapter.getPairedDevices().firstOrNull() ?: return null
                return PairedTarget(name = paired.name, address = paired.address)
            }

            override fun openStream(timeoutMillis: Long): BlockingDuplexByteStream {
                if (!adapter.isEnabled() && !adapter.enable()) {
                    throw IOException("USB Bluetooth adapter is not enabled")
                }
                val target = pairedTarget()
                    ?: throw IOException("No paired iPhone found on USB Bluetooth adapter")
                return adapter.openRfcommStream(target.address, IAP2_IPHONE_UUID)
            }

            override fun close() {
                // Lifecycle is owned by the USB dongle attach/page session so link keys & HCI stay warm.
            }
        }

        @Volatile
        override var bringUpFinished: Boolean = false
            private set

        @Volatile
        override var status: WirelessAdapterStatus = computeStatus()
            private set

        override val host: AdapterBluetoothHost?
            get() = if (adapter.isEnabled()) adapterHost else null

        override fun refresh(carHotspotOn: Boolean?): WirelessAdapterStatus {
            val info = adapter.getStatus()
            if (!info.isSupported) {
                // On cold boot, USB host enumeration may lag behind activity launch by a few seconds.
                if (coldBootAttempts < MAX_COLD_BOOT_RETRIES && !closed.get()) {
                    scheduleRetry(carHotspotOn, delayMs = 1_000L)
                } else {
                    bringUpFinished = true
                }
                val next = WirelessAdapterStatus(
                    plugged = false,
                    named = false,
                    flowEffective = false,
                    sentence = if (bringUpFinished) {
                        "USB Bluetooth adapter not detected"
                    } else {
                        "Scanning USB bus for Bluetooth adapter..."
                    },
                )
                status = next
                return next
            }

            if (info.isEnabled) {
                coldBootAttempts = 0
                bringUpFinished = true
                val current = computeStatus()
                status = current
                return current
            }

            if (starting.compareAndSet(false, true)) {
                val attempt = ++coldBootAttempts
                logLine("USB Bluetooth dongle detected (${info.vendorLabel ?: "USB BT"}); starting HCI stack (attempt $attempt/$MAX_COLD_BOOT_RETRIES)")
                Thread({
                    var enabledOk = false
                    try {
                        enabledOk = runCatching { adapter.enable() }.getOrDefault(false)
                        if (enabledOk || attempt >= MAX_COLD_BOOT_RETRIES) {
                            bringUpFinished = true
                        }
                        val updated = computeStatus()
                        status = updated
                        logLine(
                            if (enabledOk) {
                                "USB Bluetooth ready: ${updated.sentence}"
                            } else {
                                "${updated.sentence} (attempt $attempt/$MAX_COLD_BOOT_RETRIES)"
                            },
                        )
                        mainHandler.post { onStatus(updated) }
                    } finally {
                        starting.set(false)
                        if (!enabledOk && !closed.get() && attempt < MAX_COLD_BOOT_RETRIES) {
                            scheduleRetry(carHotspotOn, delayMs = 1_500L)
                        }
                    }
                }, "UsbAdapterBringUp").apply {
                    isDaemon = true
                    start()
                }
            }

            val current = computeStatus()
            status = current
            return current
        }

        private fun scheduleRetry(carHotspotOn: Boolean?, delayMs: Long) {
            mainHandler.postDelayed({
                if (!closed.get() && !adapter.isEnabled()) {
                    val updated = refresh(carHotspotOn)
                    onStatus(updated)
                }
            }, delayMs)
        }

        override fun resumeDiscovery() {
            // Scan remains enabled in standby.
        }

        override fun releaseAndWait() {
            runCatching { adapter.releaseForWirelessHandoffStandby() }
        }

        override fun close() {
            closed.set(true)
            mainHandler.removeCallbacksAndMessages(null)
        }

        private fun computeStatus(): WirelessAdapterStatus {
            val info = adapter.getStatus()
            if (!info.isSupported) {
                return WirelessAdapterStatus(
                    plugged = false,
                    named = false,
                    flowEffective = false,
                    sentence = "USB Bluetooth adapter not detected",
                )
            }
            if (!info.isEnabled) {
                val detail = adapter.lastColdBootDetail?.let { " [$it]" } ?: ""
                val msg = if (!info.hasPermission || info.awaitingPermission) {
                    "Grant USB permission for Bluetooth adapter$detail"
                } else {
                    "Starting USB Bluetooth adapter (${info.vendorLabel ?: "USB BT"})$detail..."
                }
                return WirelessAdapterStatus(
                    plugged = true,
                    named = false,
                    flowEffective = false,
                    sentence = msg,
                )
            }
            val target = adapterHost.pairedTarget()
            return if (target != null) {
                WirelessAdapterStatus(
                    plugged = true,
                    named = true,
                    flowEffective = true,
                    sentence = "Paired: ${target.name ?: target.address}",
                )
            } else {
                WirelessAdapterStatus(
                    plugged = true,
                    named = true,
                    flowEffective = false,
                    sentence = "Ready (${info.localBdAddr ?: "DiPlay"}) — pair iPhone in iOS Bluetooth",
                )
            }
        }

        private fun logLine(line: String) {
            preSessionLogs.add(line)
            while (preSessionLogs.size > 100) {
                preSessionLogs.poll()
            }
            runCatching { onLine(line) }
        }

        private companion object {
            const val MAX_COLD_BOOT_RETRIES = 12
        }
    }

    companion object {
        private val preSessionLogs = ConcurrentLinkedQueue<String>()

        @Volatile
        private var sharedAdapter: UsbBtBluetoothAdapter? = null

        @Volatile
        private var pairingCallback: UsbBtPairingAgent.PairingUiCallback? = null

        fun setPairingUiCallback(callback: UsbBtPairingAgent.PairingUiCallback?) {
            pairingCallback = callback
            sharedAdapter?.pairingUiCallback = callback
        }

        @Synchronized
        fun getOrCreateAdapter(context: Context): UsbBtBluetoothAdapter {
            val existing = sharedAdapter
            if (existing != null) {
                if (existing.pairingUiCallback == null && pairingCallback != null) {
                    existing.pairingUiCallback = pairingCallback
                }
                return existing
            }
            return UsbBtBluetoothAdapter(context.applicationContext).also { adapter ->
                adapter.pairingUiCallback = pairingCallback
                sharedAdapter = adapter
            }
        }
    }
}
