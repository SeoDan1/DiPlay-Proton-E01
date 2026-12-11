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
import android.os.IBinder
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

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val TAG = "DiPlay-MediaKeys"
        private const val SERVICE_PKG = "com.malaysia.ConnectService"
        private const val SERVICE_CLS = "com.malaysia.ConnectService.ServiceProxy"
        private const val SERVICE_ACTION = "com.malaysia.ConnectService.ServiceProxy"
        private const val SERVICE_TYPE = "ServiceProxy/InputService"
        private const val DESCRIPTOR_SERVICE = "com.malaysia.ConnectServiceApi.InputService.IInputService"
        private const val DESCRIPTOR_CALLBACK = "com.malaysia.ConnectServiceApi.InputService.IInputServiceCallback"

        private const val TX_INPUT_REGIST_CALLBACK = IBinder.FIRST_CALL_TRANSACTION + 0 // 1
        private const val TX_CB_ON_HK_SHORT_PRESS = IBinder.FIRST_CALL_TRANSACTION + 0 // 1
        private const val TX_CB_ON_HK_LONG_PRESS = IBinder.FIRST_CALL_TRANSACTION + 1 // 2
        private const val TX_CB_ON_HK_RELEASE = IBinder.FIRST_CALL_TRANSACTION + 2 // 3

        private const val KEY_WHEEL_NEXT = 200087
        private const val KEY_WHEEL_PREV = 200088

        @Volatile
        private var bound = false

        @JvmStatic
        fun ensureStarted(context: Context) {
            if (bound) return
            val appCtx = context.applicationContext ?: context
            runCatching {
                val callback = object : Binder() {
                    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                        return when (code) {
                            INTERFACE_TRANSACTION -> {
                                reply?.writeString(DESCRIPTOR_CALLBACK)
                                true
                            }
                            TX_CB_ON_HK_SHORT_PRESS -> {
                                data.enforceInterface(DESCRIPTOR_CALLBACK)
                                val keyCode = data.readInt()
                                val handled = handleWheelKey(keyCode)
                                Log.i(TAG, "ConnectService onHkShortPress keyCode=$keyCode handled=$handled")
                                reply?.writeNoException()
                                reply?.writeInt(if (handled) 1 else 0)
                                true
                            }
                            TX_CB_ON_HK_LONG_PRESS -> {
                                data.enforceInterface(DESCRIPTOR_CALLBACK)
                                val keyCode = data.readInt()
                                Log.i(TAG, "ConnectService onHkLongPress keyCode=$keyCode")
                                reply?.writeNoException()
                                reply?.writeInt(0)
                                true
                            }
                            TX_CB_ON_HK_RELEASE -> {
                                data.enforceInterface(DESCRIPTOR_CALLBACK)
                                val keyCode = data.readInt()
                                Log.i(TAG, "ConnectService onHkRelease keyCode=$keyCode")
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
                        Log.i(TAG, "onServiceConnected name=$name binder=$service")
                        if (service == null) return
                        val data = Parcel.obtain()
                        val reply = Parcel.obtain()
                        try {
                            // Exact AIDL signature: int[] InputRegistCallback(int[] keys, IInputServiceCallback cb)
                            data.writeInterfaceToken(DESCRIPTOR_SERVICE)
                            data.writeIntArray(intArrayOf(KEY_WHEEL_NEXT, KEY_WHEEL_PREV))
                            data.writeStrongBinder(callback)
                            service.transact(TX_INPUT_REGIST_CALLBACK, data, reply, 0)
                            reply.readException()
                            val registered = reply.createIntArray()
                            Log.i(TAG, "Registered Proton X50 wheel media keys: ${registered?.contentToString()}")
                        } catch (t: Throwable) {
                            bound = false
                            Log.w(TAG, "Failed to register wheel keys with ConnectService", t)
                        } finally {
                            reply.recycle()
                            data.recycle()
                        }
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        bound = false
                        Log.i(TAG, "Disconnected from ConnectService")
                    }
                }

                val intent = Intent(SERVICE_ACTION).apply {
                    setPackage(SERVICE_PKG)
                    setClassName(SERVICE_PKG, SERVICE_CLS)
                    type = SERVICE_TYPE
                }
                val ok = appCtx.bindService(intent, conn, Context.BIND_AUTO_CREATE)
                bound = ok
                Log.i(TAG, "bindService(ConnectService ServiceProxy/InputService) -> $ok")
            }.onFailure {
                bound = false
                Log.w(TAG, "Exception starting ConnectService key bridge", it)
            }
        }

        private fun handleWheelKey(keyCode: Int): Boolean {
            val mediaKey = when (keyCode) {
                KEY_WHEEL_NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
                KEY_WHEEL_PREV -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                else -> return false
            }
            val now = SystemClock.uptimeMillis()
            val downEvent = KeyEvent(now, now, KeyEvent.ACTION_DOWN, mediaKey, 0)
            val claimed = runCatching { CarPlayMediaKeys.dispatch(downEvent) }.getOrDefault(false)
            if (claimed) {
                val upEvent = KeyEvent(now, now, KeyEvent.ACTION_UP, mediaKey, 0)
                runCatching { CarPlayMediaKeys.dispatch(upEvent) }
            }
            Log.i(TAG, "Dispatched wheel mediaKey=$mediaKey claimed=$claimed")
            return claimed
        }
    }
}
