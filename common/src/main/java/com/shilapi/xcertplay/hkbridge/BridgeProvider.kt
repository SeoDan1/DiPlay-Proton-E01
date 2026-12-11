package com.shilapi.xcertplay.hkbridge

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.database.Cursor
import android.media.AudioManager
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import com.shilapi.xcertplay.CarPlayMediaButtonReceiver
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
        private const val SERVICE_ACTION = "ServiceProxy/InputService"
        private const val SERVICE_CATEGORY = "ServiceName"
        private const val DESCRIPTOR_SERVICE = "com.malaysia.ConnectServiceApi.InputService.IInputService"
        private const val DESCRIPTOR_CALLBACK = "com.malaysia.ConnectServiceApi.InputService.IInputServiceCallback"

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
                        if (code == INTERFACE_TRANSACTION) {
                            reply?.writeString(DESCRIPTOR_CALLBACK)
                            return true
                        }
                        if (code == FIRST_CALL_TRANSACTION) {
                            data.enforceInterface(DESCRIPTOR_CALLBACK)
                            val keyCode = data.readInt()
                            val actionType = data.readInt()
                            Log.i(TAG, "ConnectService onKey keyCode=$keyCode actionType=$actionType")
                            handleWheelKey(appCtx, keyCode, actionType)
                            reply?.writeNoException()
                            return true
                        }
                        return super.onTransact(code, data, reply, flags)
                    }
                }

                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        if (service == null) {
                            Log.w(TAG, "ConnectService connected with null IBinder")
                            return
                        }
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
                    addCategory(SERVICE_CATEGORY)
                    setPackage(SERVICE_PKG)
                    setClassName(SERVICE_PKG, SERVICE_CLS)
                    type = "InputService"
                }
                val ok = appCtx.bindService(intent, conn, Context.BIND_AUTO_CREATE)
                bound = ok
                Log.i(TAG, "bindService(ConnectService InputService) -> $ok")
            }.onFailure {
                bound = false
                Log.w(TAG, "Exception starting ConnectService key bridge", it)
            }
        }

        private fun handleWheelKey(context: Context, keyCode: Int, actionType: Int) {
            if (actionType != 0) return
            val mediaKey = when (keyCode) {
                KEY_WHEEL_NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
                KEY_WHEEL_PREV -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                else -> return
            }
            val now = SystemClock.uptimeMillis()
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val event = KeyEvent(now, now, action, mediaKey, 0)
                val claimed = runCatching { CarPlayMediaKeys.dispatch(event) }.getOrDefault(false)
                Log.i(TAG, "Dispatched wheel mediaKey=$mediaKey action=$action claimed=$claimed")
                if (!claimed) {
                    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    runCatching { audioManager?.dispatchMediaKeyEvent(event) }
                    val broadcast = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                        setClass(context, CarPlayMediaButtonReceiver::class.java)
                        putExtra(Intent.EXTRA_KEY_EVENT, event)
                    }
                    context.sendBroadcast(broadcast)
                }
            }
        }
    }
}