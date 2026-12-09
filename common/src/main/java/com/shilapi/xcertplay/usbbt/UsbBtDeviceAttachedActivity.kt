package com.shilapi.xcertplay.usbbt

import android.app.Activity
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.shilapi.xcertplay.UsbBtPairingUiRouter
import com.shilapi.xcertplay.adapter.UsbAdapterRoute

class UsbBtDeviceAttachedActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val intent = intent
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE) as? UsbDevice
            }
            Log.i(TAG, "USB Bluetooth dongle attached: device=$device")
            if (device != null) {
                UsbBtPairingUiRouter.install()
                Thread({
                    runCatching {
                        UsbAdapterRoute.getOrCreateAdapter(applicationContext).enable()
                    }
                }, "diplay-usbbt-attached").apply {
                    isDaemon = true
                    start()
                }
            }
        }
        finish()
    }

    private companion object {
        const val TAG = "UsbBtDeviceAttached"
    }
}
