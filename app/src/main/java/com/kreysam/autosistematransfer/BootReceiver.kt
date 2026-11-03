package com.kreysam.autosistematransfer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Prefs.get(context, "ativo", "0") == "1") {
            try {
                Compat.iniciarServico(context, Intent(context, TransferService::class.java))
            } catch (e: Exception) {
                Reg.log(context, "Não consegui arrancar com o telemóvel: ${e.message}")
            }
        }
    }
}
