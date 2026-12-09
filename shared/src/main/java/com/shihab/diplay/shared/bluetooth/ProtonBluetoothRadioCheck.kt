package com.shihab.diplay.shared.bluetooth

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.provider.Settings
import java.util.Locale

object ProtonBluetoothRadioCheck {
    private const val SECURE_BT_ADDRESS = "neu_bluetooth_address"
    private const val SECURE_BT_ADDR_VALID = "neu_bluetooth_addr_valid"

    fun isCarBluetoothAvailable(context: Context): Boolean {
        val valid = Settings.Secure.getInt(context.contentResolver, SECURE_BT_ADDR_VALID, 0)
        val mac = resolveLocalBluetoothMac(context)
        if (valid == 1 || (mac.length == 17 && mac != "00:00:00:00:00:00" && mac != "02:00:00:00:00:00")) {
            return true
        }
        val adapter = BluetoothAdapter.getDefaultAdapter()
        return adapter != null && adapter.isEnabled
    }

    fun resolveLocalBluetoothMac(context: Context): String {
        val neuAddr = Settings.Secure.getString(context.contentResolver, SECURE_BT_ADDRESS)
        if (!neuAddr.isNullOrBlank() && neuAddr.trim().length == 17) {
            return neuAddr.trim().uppercase(Locale.US)
        }
        return BluetoothAdapter.getDefaultAdapter()?.address ?: "00:00:00:00:00:00"
    }
}
