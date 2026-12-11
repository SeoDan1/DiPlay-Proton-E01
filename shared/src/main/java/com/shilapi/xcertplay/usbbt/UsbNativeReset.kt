package com.shilapi.xcertplay.usbbt

import android.hardware.usb.UsbDeviceConnection
import android.util.Log

internal object UsbNativeReset {
    private const val TAG = "UsbNativeReset"

    private val libraryLoaded: Boolean = runCatching {
        System.loadLibrary("usb_bt_reset")
        true
    }.getOrElse { error ->
        Log.w(TAG, "libusb_bt_reset unavailable: ${error.message}")
        false
    }

    fun clearEndpointHalts(connection: UsbDeviceConnection, vararg endpointAddresses: Int): String {
        if (!libraryLoaded) return "jni=unloaded"
        val fd = runCatching { connection.fileDescriptor }.getOrDefault(-1)
        if (fd < 0) return "fd=invalid"
        return endpointAddresses.joinToString(",") { addr ->
            val rc = runCatching { nativeClearHalt(fd, addr) }.getOrDefault(-999)
            "0x${addr.toString(16)}:$rc"
        }
    }

    fun resetConnection(connection: UsbDeviceConnection): Int {
        if (!libraryLoaded) return -998
        val fd = runCatching { connection.fileDescriptor }.getOrDefault(-1)
        if (fd < 0) return -997
        return runCatching { nativeResetDevice(fd) }.getOrDefault(-999)
    }

    fun detachKernelDriverAndProbeClaim(connection: UsbDeviceConnection, interfaceNumber: Int): Int {
        if (!libraryLoaded) return -998
        val fd = runCatching { connection.fileDescriptor }.getOrDefault(-1)
        if (fd < 0) return -997
        return runCatching { nativeDetachAndProbeClaim(fd, interfaceNumber) }.getOrDefault(-999)
    }

    @JvmStatic
    private external fun nativeResetDevice(fd: Int): Int

    @JvmStatic
    private external fun nativeClearHalt(fd: Int, endpointAddress: Int): Int

    @JvmStatic
    private external fun nativeDetachAndProbeClaim(fd: Int, interfaceNumber: Int): Int
}