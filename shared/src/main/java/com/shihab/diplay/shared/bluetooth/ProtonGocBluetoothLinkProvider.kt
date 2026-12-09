package com.shihab.diplay.shared.bluetooth

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.IBinder
import android.os.RemoteException
import android.provider.Settings
import android.util.Log
import com.nforetek.bt.aidl.INfCallbackSpp
import com.nforetek.bt.aidl.INfCommandSpp
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ProtonGocBluetoothLinkProvider(context: Context) {

    interface DataListener {
        fun onIap2PacketReceived(packet: ByteArray)
        fun onDisconnected()
    }

    private val appContext = context.applicationContext
    private var sppService: INfCommandSpp? = null

    @Volatile private var serviceBound = false
    @Volatile private var sppConnected = false
    @Volatile private var activeRawAddr = ""

    private var directGocSocket: LocalSocket? = null
    private var directOut: OutputStream? = null
    private var directReadThread: Thread? = null

    private val bindLatch = CountDownLatch(1)
    private var connectLatch: CountDownLatch? = null
    private var dataListener: DataListener? = null
    private val rxAccumulator = ByteArrayOutputStream()

    fun setDataListener(listener: DataListener?) {
        dataListener = listener
    }

    fun isRadioAvailable(): Boolean {
        val valid = Settings.Secure.getInt(appContext.contentResolver, SECURE_BT_ADDR_VALID, 0)
        val addr = getLocalBluetoothAddress()
        return valid == 1 || (addr.length == 17 && addr != "02:00:00:00:00:00" && addr != "00:00:00:00:00:00")
    }

    fun getLocalBluetoothAddress(): String {
        val addr = Settings.Secure.getString(appContext.contentResolver, SECURE_BT_ADDRESS)
        return if (!addr.isNullOrBlank() && addr.length == 17) {
            addr.uppercase(Locale.US)
        } else {
            "00:00:00:00:00:00"
        }
    }

    fun getLocalBluetoothName(): String {
        return Settings.Secure.getString(appContext.contentResolver, SECURE_BT_NAME) ?: "Proton"
    }

    fun bindServiceBlocking(timeoutMs: Long = 3000L): Boolean {
        if (serviceBound && sppService != null) return true
        val intent = Intent(NF_SPP_ACTION).apply {
            setPackage(NF_BT_PACKAGE)
        }
        val started = appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        if (!started) {
            Log.e(TAG, "Failed to bind to $NF_SPP_ACTION")
            return false
        }
        return try {
            bindLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    fun connectIap2Spp(iphoneMac: String, timeoutMs: Long = 10000L): Boolean {
        if (!bindServiceBlocking(3000L)) return false
        val service = sppService ?: return false

        val rawMac = toGocAddr(iphoneMac)
        activeRawAddr = rawMac
        connectLatch = CountDownLatch(1)

        return try {
            service.RegRfcommUuid(IAP2_CARPLAY_UUID_COMPACT, IAP2_CARPLAY_UUID_COMPACT.length)
            val requested = service.reqSppConnectbyUuid(rawMac, IAP2_CARPLAY_UUID_COMPACT)
            if (!requested) {
                Log.w(TAG, "reqSppConnectbyUuid returned false for $rawMac")
            }
            val connected = connectLatch?.await(timeoutMs, TimeUnit.MILLISECONDS) == true
            if (connected) {
                tryOpenDirectGocSocket()
            }
            connected
        } catch (e: RemoteException) {
            Log.e(TAG, "RemoteException during connectIap2Spp", e)
            false
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    @Synchronized
    fun sendIap2Packet(packet: ByteArray): Boolean {
        directOut?.let { out ->
            try {
                out.write(packet)
                out.flush()
                return true
            } catch (e: IOException) {
                Log.w(TAG, "Direct @$GOC_SPP_ABSTRACT_SOCKET write failed, falling back to AIDL", e)
                closeDirectSocket()
            }
        }

        val service = sppService
        if (service != null && sppConnected) {
            return try {
                service.reqSppSendData(activeRawAddr, packet)
                true
            } catch (e: RemoteException) {
                Log.e(TAG, "AIDL reqSppSendData failed", e)
                false
            }
        }
        return false
    }

    fun disconnect() {
        closeDirectSocket()
        val service = sppService
        if (service != null && activeRawAddr.isNotEmpty()) {
            try {
                service.reqSppDisconnect(activeRawAddr)
            } catch (e: RemoteException) {
                Log.w(TAG, "reqSppDisconnect error", e)
            }
        }
        sppConnected = false
    }

    fun release() {
        disconnect()
        try {
            sppService?.unregisterSppCallback(sppCallback)
        } catch (_: RemoteException) {
        }
        if (serviceBound) {
            try {
                appContext.unbindService(serviceConnection)
            } catch (_: IllegalArgumentException) {
            }
            serviceBound = false
        }
    }

    private fun tryOpenDirectGocSocket() {
        try {
            val sock = LocalSocket()
            sock.connect(LocalSocketAddress(GOC_SPP_ABSTRACT_SOCKET, LocalSocketAddress.Namespace.RESERVED))
            directGocSocket = sock
            directOut = sock.outputStream
            val input: InputStream = sock.inputStream

            directReadThread = Thread({
                val buf = ByteArray(2048)
                while (!Thread.currentThread().isInterrupted && directGocSocket != null) {
                    try {
                        val n = input.read(buf)
                        if (n <= 0) break
                        feedRxBytes(buf.copyOf(n))
                    } catch (_: IOException) {
                        break
                    }
                }
            }, "GocSppDirectReader").apply { start() }
            Log.i(TAG, "Connected directly to abstract socket @$GOC_SPP_ABSTRACT_SOCKET")
        } catch (_: IOException) {
            Log.i(TAG, "Direct @$GOC_SPP_ABSTRACT_SOCKET unavailable; using AIDL stream")
            closeDirectSocket()
        }
    }

    private fun closeDirectSocket() {
        directReadThread?.interrupt()
        directReadThread = null
        try {
            directGocSocket?.close()
        } catch (_: IOException) {
        }
        directGocSocket = null
        directOut = null
    }

    @Synchronized
    private fun feedRxBytes(chunk: ByteArray?) {
        if (chunk == null || chunk.isEmpty()) return
        rxAccumulator.write(chunk, 0, chunk.size)
        val data = rxAccumulator.toByteArray()
        var offset = 0

        while (offset < data.size) {
            if ((data[offset].toInt() and 0xFF) != 0xFF) {
                offset++
                continue
            }
            if (offset + 4 > data.size) break
            if ((data[offset + 1].toInt() and 0xFF) != 0x5A) {
                offset++
                continue
            }
            val packetLen = ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
            if (packetLen < 4 || packetLen > 4096) {
                offset += 2
                continue
            }
            if (offset + packetLen > data.size) break

            val packet = data.copyOfRange(offset, offset + packetLen)
            offset += packetLen
            dataListener?.onIap2PacketReceived(packet)
        }

        rxAccumulator.reset()
        if (offset < data.size) {
            val hasNonZero = (offset until data.size).any { data[it] != 0.toByte() }
            if (hasNonZero) {
                rxAccumulator.write(data, offset, data.size - offset)
            }
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            sppService = INfCommandSpp.Stub.asInterface(service)
            serviceBound = true
            try {
                sppService?.registerSppCallback(sppCallback)
            } catch (e: RemoteException) {
                Log.e(TAG, "registerSppCallback failed", e)
            }
            bindLatch.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBound = false
            sppConnected = false
            sppService = null
            dataListener?.onDisconnected()
        }
    }

    private val sppCallback = object : INfCallbackSpp.Stub() {
        override fun onSppServiceReady() {}

        override fun onSppStateChanged(address: String?, deviceName: String?, prevState: Int, newState: Int) {
            if (newState == STATE_CONNECTED) {
                sppConnected = true
                connectLatch?.countDown()
            } else if (newState == STATE_READY && sppConnected) {
                sppConnected = false
                closeDirectSocket()
                dataListener?.onDisconnected()
            }
        }

        override fun onSppErrorResponse(address: String?, errorCode: Int) {
            Log.e(TAG, "onSppErrorResponse: $address code=$errorCode")
        }

        override fun retSppConnectedDeviceAddressList(
            totalNum: Int,
            addressList: Array<out String>?,
            nameList: Array<out String>?
        ) {}

        override fun onSppDataReceived(address: String?, receivedData: ByteArray?) {
            if (directGocSocket == null) {
                feedRxBytes(receivedData)
            }
        }

        override fun onSppSendData(address: String?, length: Int) {}

        override fun onSppAppleIapAuthenticationRequest(address: String?) {}
    }

    companion object {
        private const val TAG = "ProtonGocBtProvider"
        private const val IAP2_CARPLAY_UUID_COMPACT = "00000000decafadedecadeafdecacafe"
        private const val NF_BT_PACKAGE = "com.nforetek.bt"
        private const val NF_SPP_ACTION = "com.nforetek.bt.service.NfServiceSpp"
        private const val GOC_SPP_ABSTRACT_SOCKET = "goc_spp"

        private const val SECURE_BT_ADDRESS = "neu_bluetooth_address"
        private const val SECURE_BT_NAME = "neu_bluetooth_name"
        private const val SECURE_BT_ADDR_VALID = "neu_bluetooth_addr_valid"

        private const val STATE_READY = 110
        private const val STATE_CONNECTED = 140

        fun toGocAddr(mac: String?): String =
            mac?.replace(":", "")?.trim()?.uppercase(Locale.US) ?: ""
    }
}
