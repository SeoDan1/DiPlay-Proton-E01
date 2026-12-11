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
import com.shilapi.xcertplay.CarPlayMediaButtonReceiver

/**
 * Binds to the Proton X50 head unit's ConnectService InputService on process start,
 * subscribes to steering-wheel Next (200087) and Previous (200088) keys, and forwards
 * short presses into DiPlay's CarPlayMediaButtonReceiver during active CarPlay sessions.
 */
class BridgeProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        runCatching {
            val appCtx = context?.applicationContext ?: context ?: return false
            ConnectServiceKeyBridge.start(appCtx)
        }.onFailure {
            Log.w(TAG, "Failed to start ConnectService key bridge", it)
        }
        return false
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

    private object ConnectServiceKeyBridge {
        private const val SERVICE_PKG = "com.malaysia.ConnectService"
        private const val SERVICE_CLS = "com.malaysia.ConnectService.ServiceProxy"
        private const val SERVICE_ACTION = "ServiceProxy/InputService"
        private const val SERVICE_CATEGORY = "ServiceName"
        private const val DESCRIPTOR_SERVICE = "com.malaysia.ConnectServiceApi.InputService.IInputService"
        private const val DESCRIPTOR_CALLBACK = "com.malaysia.ConnectServiceApi.InputService.IInputServiceCallback"

        private const val KEY_WHEEL_NEXT = 200087
        private const val KEY_WHEEL_PREV = 200088
        private const val KEY_ACTION_SHORT_PRESS = 0

        @Volatile
        private var started = false

        fun start(context: Context) {
            if (started) return
            started = true

            val callback = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == INTERFACE_TRANSACTION) {
                        reply?.writeString(DESCRIPTOR_CALLBACK)
                        return true
                    }
                    if (code == FIRST_CALL_TRANSACTION) {
                        data.enforceInterface(DESCRIPTOR_CALLBACK)
                        val keyCode = data.readInt()
                        val actionType = data.readInt()
                        handleWheelKey(context, keyCode, actionType)
                        reply?.writeNoException()
                        return true
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service == null) return
                    val data = Parcel.obtain()
                    val reply = Parcel.obtain()
                    try {
                        data.writeInterfaceToken(DESCRIPTOR_SERVICE)
                        data.writeStrongBinder(callback)
                        data.writeIntArray(intArrayOf(KEY_WHEEL_NEXT, KEY_WHEEL_PREV))
                        service.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0)
                        reply.readException()
                        Log.i(TAG, "Registered Proton X50 wheel media keys (200087, 200088)")
                    } catch (t: Throwable) {
                        Log.w(TAG, "Failed to register wheel keys with ConnectService", t)
                    } finally {
                        reply.recycle()
                        data.recycle()
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    Log.i(TAG, "Disconnected from ConnectService")
                }
            }

            val intent = Intent(SERVICE_ACTION).apply {
                addCategory(SERVICE_CATEGORY)
                setPackage(SERVICE_PKG)
                setClassName(SERVICE_PKG, SERVICE_CLS)
                type = "InputService"
            }
            val bound = context.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            Log.i(TAG, "bindService(ConnectService InputService) -> $bound")
        }

        private fun handleWheelKey(context: Context, keyCode: Int, actionType: Int) {
            if (actionType != KEY_ACTION_SHORT_PRESS) return
            val mediaKey = when (keyCode) {
                KEY_WHEEL_NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
                KEY_WHEEL_PREV -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                else -> return
            }
            Log.i(TAG, "Wheel key $keyCode -> mediaKey=$mediaKey")
            val now = SystemClock.uptimeMillis()
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val event = KeyEvent(now, now, action, mediaKey, 0)
                val broadcast = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                    setClass(context, CarPlayMediaButtonReceiver::class.java)
                    putExtra(Intent.EXTRA_KEY_EVENT, event)
                }
                context.sendBroadcast(broadcast)
            }
        }
    }

    private companion object {
        private const val TAG = "DiPlay-MediaKeys"
    }
}