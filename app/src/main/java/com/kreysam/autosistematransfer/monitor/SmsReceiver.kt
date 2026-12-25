package com.kreysam.autosistematransfer.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (Prefs.get(context, "ativo", "0") != "1") return

        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (msgs == null || msgs.isEmpty()) return
        val remetente = msgs[0].displayOriginatingAddress ?: ""
        val corpo = msgs.joinToString("") { it.displayMessageBody ?: "" }
        val ts = msgs[0].timestampMillis

        val pagamentosLigados = Prefs.get(context, "pagAtivo", "1") != "0"
        if (!pagamentosLigados || !Sender.aceita(context, remetente, corpo)) {
            // não é pagamento: se for um cliente a escrever, manda ao bot (atendimento por SMS)
            if (Prefs.get(context, "cliAtivo", "0") == "1" && Sender.eCliente(remetente)) {
                if (Sender.limiteCliente(remetente)) {
                    Sender.log(context, "🛑 $remetente escreve demasiado (limite 6 em 10 min) → ignorado")
                    return
                }
                Sender.log(context, "💬 SMS de cliente ($remetente) → bot")
                Sender.enfileirar(context, remetente, corpo, ts, "cli")
                val pend = goAsync()
                val appCli = context.applicationContext
                Thread {
                    try {
                        Sender.processarFila(appCli)
                    } finally {
                        pend.finish()
                    }
                }.start()
            } else {
                Sender.log(context, "➖ Ignorado (remetente: $remetente)")
            }
            return
        }

        PagamentoNotifier.notificar(context.applicationContext, corpo)
        EncaminharSms.encaminhar(context.applicationContext, remetente, corpo)

        Sender.enfileirar(context, remetente, corpo, ts)
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            try {
                Sender.processarFila(app)
            } finally {
                pending.finish()
            }
        }.start()
    }
}
