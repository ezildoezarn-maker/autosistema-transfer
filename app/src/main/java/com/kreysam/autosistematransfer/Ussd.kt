package com.kreysam.autosistematransfer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Marcar o USSD no SIM certo. */
object Ussd {

    class RespostaDireta(val recebeu: Boolean, val texto: String, val semResposta: Boolean)

    fun temCall(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

    fun temEstado(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    /** SIMs ativos, pela ordem da ranhura: posição 0 = SIM1, posição 1 = SIM2. */
    fun subs(ctx: Context): List<SubscriptionInfo> = try {
        if (!temEstado(ctx)) emptyList()
        else ctx.getSystemService(SubscriptionManager::class.java)
            ?.activeSubscriptionInfoList.orEmpty().sortedBy { it.simSlotIndex }
    } catch (e: Exception) {
        emptyList()
    }

    fun nomes(ctx: Context): List<String> = subs(ctx).mapIndexed { i, s ->
        "SIM${i + 1}: ${s.carrierName ?: s.displayName ?: "?"}"
    }

    /** "SIM1" -> 0, "SIM2" -> 1 */
    fun slotDe(sim: String): Int = if (Txt.norm(sim).contains("2")) 1 else 0

    private fun handleDe(ctx: Context, sub: SubscriptionInfo): PhoneAccountHandle? {
        return try {
            val tc = ctx.getSystemService(TelecomManager::class.java) ?: return null
            val tm = ctx.getSystemService(TelephonyManager::class.java)
            for (h in tc.callCapablePhoneAccounts) {
                if (Build.VERSION.SDK_INT >= 30 && tm != null && tm.getSubscriptionId(h) == sub.subscriptionId) return h
                if (h.id == sub.subscriptionId.toString()) return h
                val icc = sub.iccId
                if (!icc.isNullOrEmpty() && h.id.contains(icc)) return h
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    /** Marca o código (por exemplo *162#) no SIM indicado. Devolve null se correu bem, ou o motivo do erro. */
    fun discar(ctx: Context, codigo: String, slot: Int): String? {
        if (!temCall(ctx)) return "Falta a permissão de Telefone"
        if (!temEstado(ctx)) return "Falta a permissão Estado do telefone (para escolher o SIM)"
        val lista = subs(ctx)
        if (lista.isEmpty()) return "Nenhum SIM ativo"
        val sub = lista.getOrNull(slot) ?: return "SIM${slot + 1} não está disponível"
        return try {
            val tc = ctx.getSystemService(TelecomManager::class.java) ?: return "Telecom indisponível"
            val extras = Bundle()
            val h = handleDe(ctx, sub)
            if (h != null) {
                extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, h)
            } else if (lista.size > 1) {
                // com dois SIMs nunca marcar "às cegas": podia sair do SIM errado
                return "Não consegui escolher o SIM${slot + 1} neste aparelho"
            }
            extras.putInt("com.android.phone.extra.slot", slot)
            tc.placeCall(Uri.parse("tel:" + Uri.encode(codigo)), extras)
            null
        } catch (e: SecurityException) {
            "Sem permissão para marcar: ${e.message}"
        } catch (e: Exception) {
            "Erro ao marcar: ${e.message}"
        }
    }

    /** Modo direto: um só pedido USSD com tudo dentro (por exemplo *162*8*2*100*841234567#). Não usa acessibilidade. */
    fun direto(ctx: Context, codigo: String, slot: Int, esperaMs: Long): RespostaDireta {
        if (!temCall(ctx)) return RespostaDireta(false, "Falta a permissão de Telefone", false)
        if (!temEstado(ctx)) return RespostaDireta(false, "Falta a permissão Estado do telefone", false)
        val lista = subs(ctx)
        if (lista.isEmpty()) return RespostaDireta(false, "Nenhum SIM ativo", false)
        val sub = lista.getOrNull(slot) ?: return RespostaDireta(false, "SIM${slot + 1} não está disponível", false)
        if (Build.VERSION.SDK_INT < 26) return diretoAntigo(ctx, codigo, slot, esperaMs)
        return diretoApi26(ctx, codigo, sub, esperaMs)
    }

    /** Android 7: não há resposta direta do USSD; marca e lê o primeiro ecrã pela acessibilidade. */
    private fun diretoAntigo(ctx: Context, codigo: String, slot: Int, esperaMs: Long): RespostaDireta {
        val (texto, ultimo) = Engine.consultaInterativa(ctx, codigo, emptyList(), slot, maxOf(5L, esperaMs / 1000)) { it }
        return if (texto != null) RespostaDireta(true, texto, false) else RespostaDireta(false, ultimo, true)
    }

    private fun diretoApi26(ctx: Context, codigo: String, sub: android.telephony.SubscriptionInfo, esperaMs: Long): RespostaDireta {
        val base = ctx.getSystemService(TelephonyManager::class.java)
            ?: return RespostaDireta(false, "TelephonyManager indisponível", false)
        val tm = base.createForSubscriptionId(sub.subscriptionId)
        val fila = LinkedBlockingQueue<RespostaDireta>()
        val cb = object : TelephonyManager.UssdResponseCallback() {
            override fun onReceiveUssdResponse(telephonyManager: TelephonyManager, request: String, response: CharSequence) {
                fila.offer(RespostaDireta(true, response.toString(), false))
            }

            override fun onReceiveUssdResponseFailed(telephonyManager: TelephonyManager, request: String, failureCode: Int) {
                fila.offer(RespostaDireta(false, "O telemóvel/operador recusou o USSD (código $failureCode)", false))
            }
        }
        return try {
            tm.sendUssdRequest(codigo, cb, Handler(Looper.getMainLooper()))
            fila.poll(esperaMs, TimeUnit.MILLISECONDS) ?: RespostaDireta(false, "Sem resposta do USSD", true)
        } catch (e: SecurityException) {
            RespostaDireta(false, "Sem permissão: ${e.message}", false)
        } catch (e: Exception) {
            RespostaDireta(false, "Erro USSD: ${e.message}", false)
        }
    }
}
