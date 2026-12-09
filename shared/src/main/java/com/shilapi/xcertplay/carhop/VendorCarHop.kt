package com.shilapi.xcertplay.carhop

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.shihab.diplay.shared.bluetooth.ProtonBluetoothRadioCheck
import com.shihab.diplay.shared.bluetooth.ProtonGocBluetoothLinkProvider
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import com.shilapi.xcertplay.transport.Iap2BluetoothLink
import com.shilapi.xcertplay.transport.PairedTarget
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Proton X50 (ATLAS / ECARX E01) vendor Bluetooth hop loaded reflectively by [CarBluetoothHops].
 */
internal class VendorCarHop : CarBluetoothTransportHop {

    @Volatile
    private var activeProvider: ProtonGocBluetoothLinkProvider? = null

    override fun applies(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo("com.nforetek.bt", 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    override fun ready(context: Context): Boolean {
        return ProtonBluetoothRadioCheck.isCarBluetoothAvailable(context)
    }

    override fun localName(context: Context): String? {
        return Settings.Secure.getString(context.contentResolver, "neu_bluetooth_name")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    override fun connectedPhones(context: Context): List<CarBluetoothPhone> {
        return emptyList()
    }

    override fun note(context: Context): String? {
        return "Uses Proton X50 Goodocom / nForeTek Bluetooth service (com.nforetek.bt)"
    }

    override fun status(context: Context): String? {
        return if (ready(context)) "Proton Bluetooth ready" else "Car Bluetooth radio unavailable"
    }

    override fun maintenance(context: Context): CarBluetoothMaintenance? = null

    override fun performMaintenance(context: Context, id: String): String {
        return "No maintenance action required"
    }

    override fun busy(context: Context): Boolean = false

    override fun idleAfterSession(context: Context) {
        activeProvider?.release()
        activeProvider = null
    }

    override fun link(
        context: Context,
        configuredAddress: String?,
        localAddress: String?,
        onDiagnostic: (String) -> Unit,
    ): Iap2BluetoothLink {
        val provider = ProtonGocBluetoothLinkProvider(context)
        activeProvider = provider

        val resolvedLocalMac = localAddress
            ?.takeIf { it.isNotBlank() && it != "00:00:00:00:00:00" }
            ?: ProtonBluetoothRadioCheck.resolveLocalBluetoothMac(context)

        val resolvedLocalName = localName(context)

        return object : Iap2BluetoothLink {
            override val localAddress: String? = resolvedLocalMac
            override val localName: String? = resolvedLocalName

            override fun target(): PairedTarget? {
                val addr = configuredAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                return PairedTarget(name = "iPhone", address = addr)
            }

            override fun open(): BlockingDuplexByteStream {
                val targetPhone = target()
                    ?: throw IOException("No target iPhone MAC configured for Proton Bluetooth hop")

                val rxQueue = LinkedBlockingQueue<ByteArray>()
                val closed = AtomicBoolean(false)

                provider.setDataListener(object : ProtonGocBluetoothLinkProvider.DataListener {
                    override fun onIap2PacketReceived(packet: ByteArray) {
                        if (!closed.get() && packet.isNotEmpty()) {
                            rxQueue.offer(packet)
                        }
                    }

                    override fun onDisconnected() {
                        closed.set(true)
                        rxQueue.offer(ByteArray(0))
                    }
                })

                onDiagnostic("ProtonGocBluetoothLinkProvider connecting to ${targetPhone.address}")
                val connected = provider.connectIap2Spp(targetPhone.address, 10_000L)
                if (!connected) {
                    provider.release()
                    throw IOException("Proton X50 gocsdk failed to open iAP2 SPP to ${targetPhone.address}")
                }

                return object : BlockingDuplexByteStream {
                    override fun send(data: ByteArray) {
                        if (closed.get() || !provider.sendIap2Packet(data)) {
                            throw IOException("Failed to send iAP2 packet over Proton goc_spp")
                        }
                    }

                    override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray? {
                        if (closed.get() && rxQueue.isEmpty()) return null
                        val chunk = if (timeoutMillis <= 0L) {
                            rxQueue.poll()
                        } else {
                            rxQueue.poll(timeoutMillis, TimeUnit.MILLISECONDS)
                        } ?: return null

                        if (chunk.isEmpty()) return null
                        return if (chunk.size <= maxBytes) chunk else chunk.copyOf(maxBytes)
                    }

                    override fun close() {
                        closed.set(true)
                        rxQueue.offer(ByteArray(0))
                        provider.release()
                    }
                }
            }

            override fun idleAfterSession() {
                provider.release()
                if (activeProvider === provider) {
                    activeProvider = null
                }
            }
        }
    }
}
