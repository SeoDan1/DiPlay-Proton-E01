package com.shihab.diplay.shared.bluetooth

import android.bluetooth.BluetoothAdapter
import android.content.Context

object ProtonBluetoothRadioCheck {

    @JvmStatic
    fun isCarBluetoothAvailable(context: Context): Boolean {
        val protonProvider = ProtonGocBluetoothLinkProvider(context)
        if (protonProvider.isRadioAvailable()) {
            return true
        }
        val adapter = BluetoothAdapter.getDefaultAdapter()
        return adapter != null && adapter.isEnabled
    }

    @JvmStatic
    fun resolveLocalBluetoothMac(context: Context): String {
        val protonProvider = ProtonGocBluetoothLinkProvider(context)
        val protonMac = protonProvider.getLocalBluetoothAddress()
        if (protonMac != "00:00:00:00:00:00" && protonMac != "02:00:00:00:00:00") {
            return protonMac
        }
        return BluetoothAdapter.getDefaultAdapter()?.address ?: "00:00:00:00:00:00"
    }
}
