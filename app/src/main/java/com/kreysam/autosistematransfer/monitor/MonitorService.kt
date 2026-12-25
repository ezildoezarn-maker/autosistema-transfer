package com.kreysam.autosistematransfer.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*

/** Mantém o processo vivo e reenvia, a cada 10 s, os SMS que ficaram na fila. */
class MonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var jobSms: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("monitor", "Monitor", NotificationManager.IMPORTANCE_LOW))
        }
        val n: Notification = NotificationCompat.Builder(this, "monitor")
            .setContentTitle("Autosistema Monitor")
            .setContentText("A monitorizar SMS M-Pesa / eMola")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(2, n)

        if (jobSms?.isActive != true) {
            jobSms = scope.launch {
                while (isActive) {
                    var havia = false
                    try {
                        havia = SmsSaida.processar(this@MonitorService)
                    } catch (e: Exception) {
                        Sender.log(this@MonitorService, "Erro SMS: ${e.message}")
                    }
                    delay(if (havia) 500L else 4_000L)
                }
            }
        }

        if (job?.isActive != true) {
            job = scope.launch {
                while (isActive) {
                    try {
                        Sender.processarFila(this@MonitorService)
                    } catch (e: Exception) {
                        Sender.log(this@MonitorService, "Erro: ${e.message}")
                    }
                    delay(10_000)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
