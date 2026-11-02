package com.kreysam.autosistematransfer

import android.content.Context
import android.os.Build
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import org.json.JSONObject

/**
 * Número de cada SIM: consulta (API do Android e/ou USSD configurável) e deteção automática de troca de cartão.
 */
object Numeros {

    @Volatile
    private var ocupado = false

    /** Primeiro número de telemóvel de Moçambique que aparece no texto (devolve 9 dígitos), ou null. */
    fun extrair(texto: String): String? {
        val m = Regex("(?:\\+?258)?\\s*(8[2-7]\\d{7})").find(texto.replace(" ", ""))
        return m?.groupValues?.get(1)
    }

    private fun viaApi(ctx: Context, sub: SubscriptionInfo): String? {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                val sm = ctx.getSystemService(SubscriptionManager::class.java)
                val n = sm?.getPhoneNumber(sub.subscriptionId) ?: ""
                extrair(n)?.let { return it }
            }
        } catch (e: Exception) {
        }
        try {
            @Suppress("DEPRECATION")
            extrair(sub.number ?: "")?.let { return it }
        } catch (e: Exception) {
        }
        return null
    }

    fun guardado(ctx: Context, sim: String): JSONObject {
        return try {
            JSONObject(Prefs.get(ctx, "numeros", "{}")).optJSONObject(sim) ?: JSONObject()
        } catch (e: Exception) {
            JSONObject()
        }
    }

    fun todos(ctx: Context): JSONObject = try {
        JSONObject(Prefs.get(ctx, "numeros", "{}"))
    } catch (e: Exception) {
        JSONObject()
    }

    private fun gravar(ctx: Context, sim: String, numero: String, operadora: String, origem: String) {
        synchronized(this) {
            val o = todos(ctx)
            o.put(sim, JSONObject().put("num", numero).put("op", operadora).put("t", System.currentTimeMillis()).put("via", origem))
            Prefs.set(ctx, "numeros", o.toString())
        }
    }

    private fun limpar(ctx: Context, sim: String) {
        synchronized(this) {
            val o = todos(ctx)
            o.remove(sim)
            Prefs.set(ctx, "numeros", o.toString())
        }
    }

    /** Consulta o número de um SIM (slot 0 ou 1). Devolve o número (9 dígitos) ou null. Tem de ser chamado fora do fio principal. */
    fun consultar(ctx: Context, slot: Int): String? {
        val sim = "SIM${slot + 1}"
        val sub = Ussd.subs(ctx).getOrNull(slot)
        if (sub == null) {
            limpar(ctx, sim)
            Reg.log(ctx, "📵 $sim: sem cartão")
            return null
        }
        val op = sub.carrierName?.toString() ?: sub.displayName?.toString() ?: ""

        // 1.º: o próprio Android, se o cartão tiver o número gravado
        viaApi(ctx, sub)?.let {
            gravar(ctx, sim, it, op, "Android")
            Reg.log(ctx, "📱 $sim ($op): $it (lido do Android)")
            return it
        }

        // 2.º: USSD configurado para este SIM
        val eVoda = op.contains("vodacom", true) || op.contains("vodafone", true) || op.equals("vm", true)
        var codigo = Prefs.get(ctx, "ussdNum${slot + 1}").trim()
        if (codigo.isEmpty() && eVoda) codigo = "*111#"
        if (codigo.isEmpty()) {
            Reg.log(ctx, "ℹ️ $sim ($op): o Android não deu o número e não há USSD configurado (Definições → Consultar número)")
            return null
        }
        var passos = Prefs.get(ctx, "passosNum${slot + 1}").lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (passos.isEmpty() && eVoda && Prefs.get(ctx, "ussdNum${slot + 1}").isBlank()) passos = listOf("11", "8", "1")
        Engine.sem.acquire()
        try {
            Reg.log(ctx, "🔍 $sim ($op): a consultar o número com $codigo${if (passos.isNotEmpty()) " + ${passos.size} resposta(s)" else ""}")
            if (passos.isEmpty()) {
                // consulta de um só passo (sem menu)
                val r = Ussd.direto(ctx, codigo, slot, 30_000L)
                if (!r.recebeu) {
                    Reg.log(ctx, "⚠️ $sim: sem resposta ao USSD $codigo (${r.texto.take(100)})")
                    return null
                }
                val n = extrair(r.texto)
                if (n == null) {
                    Reg.log(ctx, "⚠️ $sim: não encontrei um número na resposta: ${r.texto.replace("\n", " ").take(160)}")
                    return null
                }
                gravar(ctx, sim, n, op, "USSD")
                Reg.log(ctx, "📱 $sim ($op): $n (por USSD)")
                return n
            }
            // consulta por menu: código + respostas
            val capa = Capa.mostrar(ctx)
            val (n, ultimo) = try {
                Engine.consultaInterativa(ctx, codigo, passos, slot, 30L) { extrair(it) }
            } finally {
                Capa.esconder(ctx, capa)
            }
            if (n == null) {
                Reg.log(ctx, "⚠️ $sim: não encontrei o número no menu. Último ecrã: ${ultimo.replace("\n", " ").take(160)}")
                return null
            }
            gravar(ctx, sim, n, op, "USSD")
            Reg.log(ctx, "📱 $sim ($op): $n (por menu USSD)")
            return n
        } finally {
            Engine.sem.release()
        }
    }

    fun consultarTodos(ctx: Context) {
        if (ocupado) return
        ocupado = true
        Thread {
            try {
                for (slot in 0..1) consultar(ctx, slot)
            } catch (e: Exception) {
                Reg.log(ctx, "Erro ao consultar números: ${e.message}")
            } finally {
                ocupado = false
            }
        }.start()
    }

    private fun assinatura(s: SubscriptionInfo?): String =
        if (s == null) "" else "${s.subscriptionId}:${s.carrierName ?: ""}"

    /** Chamado a cada volta do serviço: se um cartão foi trocado, consulta o número desse SIM. */
    fun verificarTroca(ctx: Context) {
        try {
            if (!Ussd.temEstado(ctx)) return
            val subs = Ussd.subs(ctx)
            for (slot in 0..1) {
                val atual = assinatura(subs.getOrNull(slot))
                val chave = "simSig$slot"
                val antes = Prefs.get(ctx, chave, "?")
                if (antes == "?") {                 // primeira vez: só memoriza
                    Prefs.set(ctx, chave, atual)
                    continue
                }
                if (atual == antes) continue
                Prefs.set(ctx, chave, atual)
                val sim = "SIM${slot + 1}"
                if (atual.isEmpty()) {
                    limpar(ctx, sim)
                    Reg.log(ctx, "📵 $sim: cartão retirado")
                    Avisos.mostrar(ctx, "$sim retirado", "O cartão do $sim foi retirado.")
                    continue
                }
                Reg.log(ctx, "🔄 $sim mudou de cartão: vou consultar o número")
                Avisos.mostrar(ctx, "$sim mudou", "Detetei outro cartão no $sim. A consultar o número…")
                Thread {
                    try {
                        Thread.sleep(12_000)        // dá tempo ao cartão para apanhar rede
                        val n = consultar(ctx, slot)
                        if (n != null) Avisos.mostrar(ctx, "Número do $sim", "O $sim tem o número $n.")
                        else Avisos.mostrar(ctx, "Número do $sim", "Não consegui descobrir o número do $sim. Configure o USSD em Definições → Consultar número.")
                    } catch (e: Exception) {
                        Reg.log(ctx, "Erro ao consultar o $sim: ${e.message}")
                    }
                }.start()
            }
        } catch (e: Exception) {
        }
    }
}
