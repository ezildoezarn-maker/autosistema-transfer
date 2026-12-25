package com.kreysam.autosistematransfer.monitor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager

object EncaminharSms {

    fun temSms(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    fun temTelefone(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    // SIMs ativos, ordenados pela ranhura: posição 0 = SIM 1, posição 1 = SIM 2
    private fun subs(ctx: Context) = try {
        if (!temTelefone(ctx)) emptyList()
        else ctx.getSystemService(SubscriptionManager::class.java)
            ?.activeSubscriptionInfoList.orEmpty().sortedBy { it.simSlotIndex }
    } catch (e: Exception) { emptyList() }

    fun nomesSims(ctx: Context): List<String> =
        subs(ctx).mapIndexed { i, s -> "SIM ${i + 1} · ${s.carrierName ?: s.displayName ?: ""}" }

    private fun gestor(ctx: Context, sim: String): SmsManager? {
        val idx = if (sim == "1") 0 else if (sim == "2") 1 else -1
        if (idx >= 0) {
            val s = subs(ctx).getOrNull(idx) ?: return null
            return if (Build.VERSION.SDK_INT >= 31)
                ctx.getSystemService(SmsManager::class.java).createForSubscriptionId(s.subscriptionId)
            else @Suppress("DEPRECATION") SmsManager.getSmsManagerForSubscriptionId(s.subscriptionId)
        }
        return if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
    }

    /** Envia um SMS para um número pelo SIM escolhido ("0" padrão, "1", "2"). Devolve null se correu bem, ou o motivo do erro. */
    fun enviar(ctx: Context, destino: String, texto: String, sim: String): String? {
        return try {
            if (!temSms(ctx)) return "falta a permissão de enviar SMS"
            val sm = gestor(ctx, sim) ?: return "SIM $sim não disponível"
            val partes = sm.divideMessage(texto)
            if (partes.size > 1) sm.sendMultipartTextMessage(destino, null, partes, null, null)
            else sm.sendTextMessage(destino, null, texto, null, null)
            null
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }

    fun encaminhar(ctx: Context, remetente: String, texto: String) {
        if (!com.kreysam.autosistematransfer.Licenca.ativa(ctx)) return
        try {
            val destino = Prefs.get(ctx, "fwdNumero").trim()
            if (destino.isEmpty()) return

            // evita ciclo: nunca reenvia para quem enviou
            val a = remetente.filter { it.isDigit() }.takeLast(9)
            val b = destino.filter { it.isDigit() }.takeLast(9)
            if (a.isNotEmpty() && a == b) return

            if (!temSms(ctx)) { Sender.log(ctx, "❌ Encaminhar: falta a permissão de enviar SMS"); return }

            val sim = Prefs.get(ctx, "fwdSim", "0")
            val sm = gestor(ctx, sim)
            if (sm == null) { Sender.log(ctx, "❌ Encaminhar: SIM $sim não disponível"); return }

            val partes = sm.divideMessage(texto)
            if (partes.size > 1) sm.sendMultipartTextMessage(destino, null, partes, null, null)
            else sm.sendTextMessage(destino, null, texto, null, null)

            Sender.log(ctx, "📤 Encaminhado para $destino (${if (sim == "0") "SIM padrão" else "SIM $sim"})")
        } catch (e: Exception) {
            Sender.log(ctx, "❌ Encaminhar falhou: ${e.message}")
        }
    }
}
