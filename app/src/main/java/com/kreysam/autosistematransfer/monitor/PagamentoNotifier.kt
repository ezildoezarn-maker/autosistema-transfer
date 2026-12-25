package com.kreysam.autosistematransfer.monitor

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

object PagamentoNotifier {

    private const val CANAL = "pagamentos"
    private val OPCOES = setOf(RegexOption.IGNORE_CASE)

    fun notificar(ctx: Context, sms: String) {
        try {
            val tipo = when {
                Regex("Confirmado\\s+[A-Z0-9]{6,}", OPCOES).containsMatchIn(sms) -> "M-Pesa"
                Regex("ID\\s*(Trans|da transacao)", OPCOES).containsMatchIn(sms) -> "eMola"
                else -> return
            }

            val chave = if (tipo == "M-Pesa") {
                Regex("Confirmado\\s+([A-Z0-9]+)", OPCOES).find(sms)?.groupValues?.get(1)
            } else {
                Regex("ID\\s*(?:Trans|da transacao):\\s*([A-Z0-9.]+)\\.\\s*Receb", OPCOES)
                    .find(sms)?.groupValues?.get(1)
            } ?: "sem chave"

            val valor = Regex("Receb(?:este|eu)\\s+([\\d.,]+)\\s*MT", OPCOES)
                .find(sms)?.groupValues?.get(1)

            if (Build.VERSION.SDK_INT >= 33 &&
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) return

            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val b: Notification.Builder
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(CANAL, "Pagamentos", NotificationManager.IMPORTANCE_HIGH)
                )
                b = Notification.Builder(ctx, CANAL)
            } else {
                @Suppress("DEPRECATION")
                b = Notification.Builder(ctx)
            }

            val texto = if (valor != null) "Chave: $chave  •  ${valor}MT" else "Chave: $chave"

            b.setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("Pagamento $tipo detectado")
                .setContentText(texto)
                .setStyle(Notification.BigTextStyle().bigText(texto))
                .setAutoCancel(true)

            nm.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), b.build())
        } catch (e: Exception) {
            // a notificação nunca pode atrapalhar o envio do SMS ao bot
        }
    }
}
