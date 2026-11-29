package com.kadu.ilha

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = Config.load(context)
        if (c.enabled && c.startOnBoot && Settings.canDrawOverlays(context)) {
            try {
                IslandService.start(context)
            } catch (e: Exception) {
                // o sistema pode recusar em casos raros; a ilha volta ao abrir o app
            }
        }
    }
}
