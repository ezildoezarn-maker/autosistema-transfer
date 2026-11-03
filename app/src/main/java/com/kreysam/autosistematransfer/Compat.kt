package com.kreysam.autosistematransfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build

/** Pequenas ajudas para o app também funcionar em Android 7 (API 24/25), que não tem canais de notificação nem startForegroundService. */
object Compat {
    fun iniciarServico(ctx: Context, i: Intent) {
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
    }

    /** Cria o canal (só Android 8+). importancia: 1 = baixa, 2 = alta. */
    fun canal(nm: NotificationManager, id: String, nome: String, alta: Boolean) {
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(id, nome, if (alta) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    @Suppress("DEPRECATION")
    fun builder(ctx: Context, canal: String, alta: Boolean): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, canal)
        else Notification.Builder(ctx).setPriority(if (alta) Notification.PRIORITY_HIGH else Notification.PRIORITY_LOW)
}
