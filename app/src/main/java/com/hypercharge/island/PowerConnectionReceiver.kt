package com.hypercharge.island

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

class PowerConnectionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val prefs = PrefsManager(context)
        if (!prefs.serviceEnabled) return
        if (!Settings.canDrawOverlays(context)) return

        when (intent.action) {
            Intent.ACTION_POWER_CONNECTED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                ChargingOverlayService.sendCommand(context, ChargingOverlayService.ACTION_SYNC_STATE)
            }
            Intent.ACTION_POWER_DISCONNECTED -> {
                ChargingOverlayService.sendCommand(context, ChargingOverlayService.ACTION_SYNC_STATE)
            }
        }
    }
}
