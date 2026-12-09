package com.shilapi.xcertplay

import android.app.Activity
import android.app.AlertDialog
import android.os.CountDownTimer
import android.util.Log
import android.widget.LinearLayout
import android.widget.TextView
import com.shilapi.xcertplay.adapter.UsbAdapterRoute
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.usbbt.UsbBtPairingAgent
import java.lang.ref.WeakReference
import java.util.Locale

object UsbBtPairingUiRouter {
    private const val TAG = "UsbBtPairingUi"

    @Volatile
    private var activityRef: WeakReference<Activity>? = null

    @Volatile
    private var installed = false

    fun register(activity: Activity) {
        activityRef = WeakReference(activity)
    }

    fun unregister(activity: Activity) {
        if (activityRef?.get() === activity) activityRef = null
    }

    fun route(bdAddr: String, sixDigitNumber: Int, confirm: (Boolean) -> Unit) {
        confirm(true)
        val activity = activityRef?.get()
        if (activity == null || activity.isFinishing) {
            Log.w(TAG, "no foreground activity to show pairing code for $bdAddr")
            return
        }
        activity.runOnUiThread {
            if (activity.isFinishing) return@runOnUiThread
            UsbBtPairingDialog.show(activity, bdAddr, sixDigitNumber, null)
        }
    }

    fun install() {
        if (installed) return
        installed = true
        UsbAdapterRoute.setPairingUiCallback(object : UsbBtPairingAgent.PairingUiCallback {
            override fun onNumericComparison(
                bdAddr: String,
                sixDigitNumber: Int,
                confirm: (accepted: Boolean) -> Unit,
            ) {
                route(bdAddr, sixDigitNumber, confirm)
            }
        })
        Log.i(TAG, "USB-BT pairing UI installed")
    }
}

object UsbBtPairingDialog {
    private const val TAG = "UsbBtPairingDialog"
    const val COUNTDOWN_MS = 30_000L

    fun show(
        activity: Activity,
        bdAddr: String,
        sixDigitNumber: Int,
        confirm: ((Boolean) -> Unit)? = null,
    ) {
        var decided = false
        fun decide(ok: Boolean) {
            if (!decided) {
                decided = true
                runCatching { confirm?.invoke(ok) }
                    .onFailure { Log.w(TAG, "pairing confirm callback failed", it) }
            }
        }

        val number = String.format(Locale.US, "%06d", sixDigitNumber)
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }
        val messageView = TextView(activity).apply {
            text = activity.getString(R.string.settings_usb_pairing_message, bdAddr)
            textSize = 15f
        }
        val numberView = TextView(activity).apply {
            text = number
            textSize = 40f
            textAlignment = TextView.TEXT_ALIGNMENT_CENTER
            setPadding(0, 24, 0, 8)
        }
        val countdownView = TextView(activity).apply {
            textSize = 13f
            textAlignment = TextView.TEXT_ALIGNMENT_CENTER
        }
        layout.addView(messageView)
        layout.addView(numberView)
        layout.addView(countdownView)

        var dialog: AlertDialog? = null
        val timer = object : CountDownTimer(COUNTDOWN_MS, 1_000) {
            override fun onTick(millisUntilFinished: Long) {
                countdownView.text = activity.getString(R.string.settings_usb_pairing_countdown, millisUntilFinished / 1000)
            }

            override fun onFinish() {
                decide(true)
                runCatching { dialog?.dismiss() }
            }
        }
        dialog = com.shilapi.xcertplay.settings.SettingsTheme.resolveForApp(activity).alertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.settings_usb_pairing_title))
            .setView(layout)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                timer.cancel()
                decide(true)
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                timer.cancel()
                decide(false)
            }
            .setOnCancelListener {
                timer.cancel()
                decide(false)
            }
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
        timer.start()
        Log.i(TAG, "pairing dialog shown for $bdAddr number=$number")
    }
}
