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

    fun activateConfigAndClaimInterface0(connection: UsbDeviceConnection): String {
        if (!libraryLoaded) return "jni=unloaded"
        val fd = runCatching { connection.fileDescriptor }.getOrDefault(-1)
        if (fd < 0) return "fd=invalid"
        val cfgRc = runCatching { nativeSetConfiguration(fd, 1) }.getOrDefault(-999)
        val claimRc = runCatching { nativeClaimInterface(fd, 0) }.getOrDefault(-999)
        return "cfg=$cfgRc,claim0=$claimRc"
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

    fun controlTransfer(
        connection: UsbDeviceConnection,
        requestType: Int,
        request: Int,
        value: Int,
        index: Int,
        buffer: ByteArray?,
        offset: Int = 0,
        length: Int = buffer?.size ?: 0,
        timeoutMillis: Int,
    ): Int {
        if (!libraryLoaded) return -998
        val fd = runCatching { connection.fileDescriptor }.getOrDefault(-1)
        if (fd < 0) return -997
        return runCatching {
            nativeControlTransfer(fd, requestType, request, value, index, buffer, offset, length, timeoutMillis)
        }.getOrDefault(-999)
    }

    fun bulkTransfer(
        connection: UsbDeviceConnection,
        endpointAddress: Int,
        buffer: ByteArray,
        offset: Int = 0,
        length: Int = buffer.size,
        timeoutMillis: Int,
    ): Int {
        if (!libraryLoaded) return -998
        val fd = runCatching { connection.fileDescriptor }.getOrDefault(-1)
        if (fd < 0) return -997
        return runCatching {
            nativeBulkTransfer(fd, endpointAddress, buffer, offset, length, timeoutMillis)
        }.getOrDefault(-999)
    }

    @JvmStatic private external fun nativeResetDevice(fd: Int): Int
    @JvmStatic private external fun nativeSetConfiguration(fd: Int, configuration: Int): Int
    @JvmStatic private external fun nativeClaimInterface(fd: Int, interfaceNumber: Int): Int
    @JvmStatic private external fun nativeClearHalt(fd: Int, endpointAddress: Int): Int
    @JvmStatic private external fun nativeControlTransfer(
        fd: Int, requestType: Int, request: Int, value: Int, index: Int,
        data: ByteArray?, offset: Int, length: Int, timeoutMillis: Int,
    ): Int
    @JvmStatic private external fun nativeBulkTransfer(
        fd: Int, endpoint: Int, data: ByteArray, offset: Int, length: Int, timeoutMillis: Int,
    ): Int
}