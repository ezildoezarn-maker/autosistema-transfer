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
                    if (t.startsWith("forn:")) { fornecerDoPainel(ctx, t); continue }
                    when (t) {
                        "numero" -> {
                            Reg.log(ctx, "🛰️ Painel pediu: consultar números")
                            for (slot in 0..1) {
                                if (slot == 1) pausaEntreSims(ctx)
                                Numeros.consultar(ctx, slot)
                            }
                            Bot.enviarNumeros(ctx)
                        }
                        "saldo" -> {
                            Reg.log(ctx, "🛰️ Painel pediu: consultar MB")
                            for (slot in 0..1) {
                                if (slot == 1) pausaEntreSims(ctx)
                                consultarSaldo(ctx, slot)
                            }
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

    /** Espera uns segundos entre consultar um SIM e o outro (se juntos, o USSD do 2.º demora a trazer os dados). Só espera se os dois SIMs existem. */
    fun pausaEntreSims(ctx: Context) {
        try {
            val subs = Ussd.subs(ctx)
            if (subs.getOrNull(0) == null || subs.getOrNull(1) == null) return
            val s = (Prefs.get(ctx, "esperaSims", "5").trim().toLongOrNull() ?: 5L).coerceIn(0L, 30L)
            if (s > 0L) {
                Reg.log(ctx, "⏳ A esperar ${s}s antes de consultar o outro SIM")
                Thread.sleep(s * 1000L)
            }
        } catch (e: Exception) {
        }
    }

    /** 📦 O painel mandou fornecer MB a uma lista de números: "forn:SIM1:512:841111111,842222222". */
    private fun fornecerDoPainel(ctx: Context, cmd: String) {
        val p = cmd.split(":")
        if (p.size < 4) { Reg.log(ctx, "⚠️ Fornecimento do painel inválido"); return }
        val sim = if (p[1].uppercase() == "SIM2") "SIM2" else "SIM1"
        val mb = p[2].filter { it.isDigit() }
        val lista = Forn.numeros(p[3])
        if (mb.isEmpty() || lista.isEmpty()) { Reg.log(ctx, "⚠️ Fornecimento do painel sem MB ou sem números"); return }
        if (Forn.ativo) {
            Reg.log(ctx, "⚠️ Fornecimento do painel recusado: já há um em curso")
            Avisos.mostrar(ctx, "Fornecimento recusado", "Já há um fornecimento em curso neste telefone.")
            return
        }
        Reg.log(ctx, "🛰️ Painel pediu: fornecer $mb MB a ${lista.size} número(s) no $sim")
        Forn.iniciar(ctx, sim, mb, lista)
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
                Engine.consultaInterativa(ctx, codigo, passos, slot, 30L, true) { Engine.saldoMB(it, antes)?.toString() }
            } finally {
                Capa.esconder(ctx, capa)
            }
            val mb = v?.toDoubleOrNull()
            if (mb == null) {
                Reg.log(ctx, "⚠️ $sim: não encontrei os MB. Último ecrã: ${ultimo.replace("\n", " ").take(160)}")
                return null
            }
            Saldo.lido(ctx, sim, mb, ultimo)   // o texto do ecrã leva a validade ("Mensal: 868MB/15-Nov")
            Reg.log(ctx, "📊 $sim: ${mb.toLong()} MB")
            return mb
        } finally {
            Engine.sem.release()
        }
    }
}
