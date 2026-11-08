package com.kreysam.autosistematransfer

import android.content.Context

/**
 * Fornecimento: envia uma quantidade de MB a vários números a partir de um SIM, SEM passar pelo bot.
 * Não é venda: fica no histórico como "fornecimento" e nunca entra nas contas de vendas do bot nem do Painel.
 */
object Forn {
    @Volatile var ativo = false
    @Volatile var cancelar = false

    /** Um número por linha (ou separados por vírgula / ponto e vírgula). Aceita espaços e +258 dentro do número. */
    fun numeros(texto: String): List<String> =
        texto.split(Regex("[\\n\\r,;]+"))
            .map { it.filter { c -> c.isDigit() }.takeLast(9) }
            .filter { Regex("^8[2-7]\\d{7}$").matches(it) }
            .distinct()

    fun iniciar(ctx: Context, sim: String, mb: String, lista: List<String>) {
        if (ativo) return
        ativo = true
        cancelar = false
        Thread {
            var ok = 0
            try {
                val total = lista.size
                for ((i, num) in lista.withIndex()) {
                    if (cancelar) {
                        Prefs.set(ctx, "fornEstado", "⏹ Parado: $ok de $total feitos")
                        Reg.log(ctx, "⏹ Fornecimento parado ($ok de $total)")
                        return@Thread
                    }
                    Prefs.set(ctx, "fornEstado", "⏳ A fornecer ${i + 1} de $total: $mb MB → $num ($sim)")
                    val id = "FORN-${System.currentTimeMillis() % 100000000}-${i + 1}"
                    val p = Pedido(id, num, mb, sim, "fornecimento")
                    Engine.sem.acquire()
                    val r = try {
                        Estado.emCurso = "$id · ${p.mb}MB → ${p.numero} (${p.sim})"
                        val inv = Engine.validar(p)
                        if (inv != null) Resultado(Tipo.FALHA, inv) else Engine.executarComRepeticao(ctx, p)
                    } finally {
                        Estado.emCurso = ""
                        Engine.sem.release()
                    }
                    when (r.tipo) {
                        Tipo.OK -> {
                            ok++
                            Hist.add(ctx, id, num, mb, sim, "fornecimento", "forn", r.texto, "teste")
                            Saldo.confirmar(ctx, sim, mb.toLongOrNull() ?: 0L)
                            Bot.agendarForn(ctx, id, sim, (mb.toLongOrNull() ?: 0L).toDouble(), num)   // o bot desconta os MB, sem contar venda
                            Reg.log(ctx, "📦 Fornecido $mb MB → $num ($sim)")
                        }
                        else -> {
                            Hist.add(ctx, id, num, mb, sim, "fornecimento", "fornfalha", r.texto, "teste")
                            Reg.log(ctx, "⚠️ Fornecimento parou em $num: ${r.texto.replace("\n", " ").take(160)}")
                            Prefs.set(ctx, "fornEstado", "⚠️ Parou em $num ($ok de $total feitos): ${r.texto.take(120)}")
                            Voz.falar(ctx, "Atenção. Fornecimento parado")
                            Bot.agendar(ctx, "aviso", p, "Fornecimento parou em $num ($ok de $total feitos): ${r.texto.replace("\n", " ").take(160)}")
                            return@Thread
                        }
                    }
                    Thread.sleep(1500)
                }
                Prefs.set(ctx, "fornEstado", "✅ Fornecimento concluído: $ok de $total números ($mb MB cada)")
                Voz.falar(ctx, "Fornecimento concluído. $ok números")
            } catch (e: Exception) {
                Prefs.set(ctx, "fornEstado", "❌ Erro: ${e.message}")
            } finally {
                ativo = false
            }
        }.start()
    }
}
