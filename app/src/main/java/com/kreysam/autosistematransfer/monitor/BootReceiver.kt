package com.kreysam.autosistematransfer.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Prefs.get(context, "ativo", "0") == "1") {
            ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java))
        }
    }
}
