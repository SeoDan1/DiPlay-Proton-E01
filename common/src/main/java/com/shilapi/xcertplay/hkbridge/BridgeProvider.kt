package com.shilapi.xcertplay.hkbridge

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import com.shilapi.xcertplay.CarPlayMediaKeys

class BridgeProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        context?.let { ensureStarted(it) }
        return true
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, sa: Array<out String>?, so: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val TAG = "DiPlay-MediaKeys"
        private const val SERVICE_PKG = "com.malaysia.ConnectService"
        private const val SERVICE_CLS = "com.malaysia.ConnectService.ServiceProxy"
        private const val DESC_INPUT_SERVICE = "com.malaysia.ConnectServiceApi.InputService.IInputService"
        private const val DESC_CALLBACK = "com.malaysia.ConnectServiceApi.InputService.IInputServiceCallback"

        private const val TX_QUERY_BINDER = IBinder.FIRST_CALL_TRANSACTION + 0       // 1
        private const val TX_INPUT_REGIST_CB = IBinder.FIRST_CALL_TRANSACTION + 0    // 1
        private const val TX_CB_SHORT_PRESS = IBinder.FIRST_CALL_TRANSACTION + 0     // 1
        private const val TX_CB_LONG_PRESS = IBinder.FIRST_CALL_TRANSACTION + 1      // 2
        private const val TX_CB_RELEASE = IBinder.FIRST_CALL_TRANSACTION + 2         // 3

        private const val KEY_R_MEDIA_NEXT = 200087
        private const val KEY_R_MEDIA_PREVIOUS = 200088
        private const val DEBOUNCE_MS = 250L

        @Volatile private var started = false
        @Volatile private var connected = false
        @Volatile private var lastKeyCode = 0
        @Volatile private var lastDispatchTime = 0L

        @JvmStatic
        fun ensureStarted(context: Context) {
            if (started) return
            started = true
            val appCtx = context.applicationContext ?: context

            val callback = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    return when (code) {
                        INTERFACE_TRANSACTION -> {
                            reply?.writeString(DESCRIPTOR_CALLBACK)
                            true
                        }
                        TX_CB_SHORT_PRESS -> {
                            data.enforceInterface(DESCRIPTOR_CALLBACK)
                            val keyCode = data.readInt()
                            val claimed = handleWheelKey(keyCode)
                            Log.i(TAG, "onHkShortPress keyCode=$keyCode claimed=$claimed")
                            reply?.writeNoException()
                            reply?.writeInt(if (claimed) 1 else 0)
                            true
                        }
                        TX_CB_LONG_PRESS, TX_CB_RELEASE -> {
                            data.enforceInterface(DESCRIPTOR_CALLBACK)
                            data.readInt()
                            reply?.writeNoException()
                            reply?.writeInt(0)
                            true
                        }
                        else -> super.onTransact(code, data, reply, flags)
                    }
                }
            }

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service == null) return
                    connected = true
                    val remoteDesc = runCatching { service.interfaceDescriptor }.getOrNull()
                    Log.i(TAG, "onServiceConnected name=$name desc=$remoteDesc")

                    val inputBinder = if (remoteDesc == DESC_INPUT_SERVICE) {
                        service
                    } else {
                        querySubBinder(service, "InputService", remoteDesc)
                    }
                    if (inputBinder == null) {
                        Log.w(TAG, "Could not resolve InputService from ServiceProxy (desc=$remoteDesc)")
                        return
                    }

                    val data = Parcel.obtain()
                    val reply = Parcel.obtain()
                    try {
                        data.writeInterfaceToken(DESC_INPUT_SERVICE)
                        data.writeIntArray(intArrayOf(KEY_R_MEDIA_NEXT, KEY_R_MEDIA_PREVIOUS))
                        data.writeStrongBinder(callback)
                        inputBinder.transact(TX_INPUT_REGIST_CB, data, reply, 0)
                        reply.readException()
                        val registered = reply.createIntArray()
                        Log.i(TAG, "Registered X50 wheel keys: ${registered?.contentToString()}")
                    } catch (t: Throwable) {
                        Log.w(TAG, "InputRegistCallback failed", t)
                    } finally {
                        reply.recycle()
                        data.recycle()
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    connected = false
                    started = false
                    Log.i(TAG, "Disconnected from ConnectService")
                }
            }

            runCatching {
                val primaryIntent = Intent(SERVICE_CLS).apply {
                    setPackage(SERVICE_PKG)
                    setClassName(SERVICE_PKG, SERVICE_CLS)
                    type = "ServiceProxy/InputService"
                }
                val ok = appCtx.bindService(primaryIntent, conn, Context.BIND_AUTO_CREATE)
                Log.i(TAG, "bindService(ServiceProxy/InputService) -> $ok")

                Handler(Looper.getMainLooper()).postDelayed({
                    if (!connected) {
                        runCatching {
                            val fallbackIntent = Intent("ServiceProxy/InputService").apply {
                                addCategory("ServiceName")
                                setPackage(SERVICE_PKG)
                                setClassName(SERVICE_PKG, SERVICE_CLS)
                                type = "InputService"
                            }
                            val fallbackOk = appCtx.bindService(fallbackIntent, conn, Context.BIND_AUTO_CREATE)
                            Log.i(TAG, "bindService(fallback ServiceName/InputService) -> $fallbackOk")
                        }
                    }
                }, 1500L)
            }.onFailure {
                started = false
                Log.w(TAG, "Failed starting ConnectService key bridge", it)
            }
        }

        private fun querySubBinder(proxy: IBinder, name: String, reportedDesc: String?): IBinder? {
            val descriptors = listOfNotNull(
                reportedDesc,
                "com.malaysia.ConnectServiceApi.IServicePool",
                "com.malaysia.ConnectService.IServicePool",
                "com.malaysia.ConnectService.ServiceProxy"
            ).distinct()

            for (desc in descriptors) {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(desc)
                    data.writeString(name)
                    if (proxy.transact(TX_QUERY_BINDER, data, reply, 0)) {
                        reply.readException()
                        val binder = reply.readStrongBinder()
                        if (binder != null) return binder
                    }
                } catch (_: Throwable) {
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            }
            return null
        }

        private fun handleWheelKey(keyCode: Int): Boolean {
            val mediaKey = when (keyCode) {
                KEY_R_MEDIA_NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
                KEY_R_MEDIA_PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                else -> return false
            }

            val now = SystemClock.uptimeMillis()
            if (keyCode == lastKeyCode && (now - lastDispatchTime) < DEBOUNCE_MS) {
                return CarPlayMediaKeys.wheelHeld()
            }
            lastKeyCode = keyCode
            lastDispatchTime = now

            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, mediaKey, 0)
            val claimed = runCatching { CarPlayMediaKeys.dispatch(down) }.getOrDefault(false)
            if (claimed) {
                val up = KeyEvent(now, now, KeyEvent.ACTION_UP, mediaKey, 0)
                runCatching { CarPlayMediaKeys.dispatch(up) }
            }
            return claimed
        }
    }
}