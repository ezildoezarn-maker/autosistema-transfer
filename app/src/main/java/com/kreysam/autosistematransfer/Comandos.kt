package com.kreysam.autosistematransfer

import android.content.Context

/** Comandos que o painel manda aos telefones: consultar o número dos SIMs e os MB de cada SIM. */
object Comandos {
    @Volatile private var ocupado = false

    fun executar(ctx: Context, tipos: List<String>) {
        if (tipos.isEmpty() || ocupado) return
        ocupado = true
        Thread {
            try {
                for (t in tipos.distinct()) {
                    when (t) {
                        "numero" -> {
                            Reg.log(ctx, "🛰️ Painel pediu: consultar números")
                            for (slot in 0..1) Numeros.consultar(ctx, slot)
                            Bot.enviarNumeros(ctx)
                        }
                        "saldo" -> {
                            Reg.log(ctx, "🛰️ Painel pediu: consultar MB")
                            for (slot in 0..1) consultarSaldo(ctx, slot)
                            Bot.enviarSaida(ctx)
                        }
                    }
                }
            } catch (e: Exception) {
                Reg.log(ctx, "Erro no comando do painel: ${e.message}")
            } finally {
                ocupado = false
            }
        }.start()
    }

    /** Consulta os MB de um SIM por USSD (código + respostas do menu) e guarda/avisa o bot. */
    fun consultarSaldo(ctx: Context, slot: Int): Double? {
        val sim = "SIM${slot + 1}"
        if (Ussd.subs(ctx).getOrNull(slot) == null) return null
        val codigo = Prefs.get(ctx, "ussdSaldo${slot + 1}").trim()
        if (codigo.isEmpty()) {
            Reg.log(ctx, "ℹ️ $sim: sem USSD de consulta de MB (Definições → Consultar os MB do SIM)")
            return null
        }
        val passos = Prefs.get(ctx, "passosSaldo${slot + 1}").lines().map { it.trim() }.filter { it.isNotEmpty() }
        val antes = Prefs.get(ctx, "labelSaldo")
        Engine.sem.acquire()
        try {
            Reg.log(ctx, "🔍 $sim: a consultar os MB com $codigo")
            val capa = Capa.mostrar(ctx)
            val (v, ultimo) = try {
                Engine.consultaInterativa(ctx, codigo, passos, slot, 30L) { Engine.saldoMB(it, antes)?.toString() }
            } finally {
                Capa.esconder(ctx, capa)
            }
            val mb = v?.toDoubleOrNull()
            if (mb == null) {
                Reg.log(ctx, "⚠️ $sim: não encontrei os MB. Último ecrã: ${ultimo.replace("\n", " ").take(160)}")
                return null
            }
            Saldo.lido(ctx, sim, mb)
            Reg.log(ctx, "📊 $sim: ${mb.toLong()} MB")
            return mb
        } finally {
            Engine.sem.release()
        }
    }
}
