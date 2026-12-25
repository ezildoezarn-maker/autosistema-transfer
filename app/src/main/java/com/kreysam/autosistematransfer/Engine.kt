package com.kreysam.autosistematransfer

import android.content.Context
import android.os.PowerManager
import java.util.concurrent.Semaphore

enum class Tipo { OK, FALHA, INCERTO, ENSAIO, AVISO }   // AVISO = não envia nada e NÃO marca falha: só avisa o grupo admin

/** repetir = a falha aconteceu ANTES de qualquer megas sair, por isso é seguro tentar de novo. */
class Resultado(
    val tipo: Tipo, val texto: String, val repetir: Boolean = false,
    /** MB que o SIM tinha ANTES de enviar (lidos no ecrã do USSD), se foi possível ler. */
    val saldoAntes: Double? = null,
    /** O último passo (o que envia os megas) chegou a ser enviado? Só então os megas podem ter saído. */
    val enviouTudo: Boolean = false
)

/** Verifica se o telefone está pronto para aceitar pedidos. Se não estiver, o app nem vai buscar pedidos ao bot. */
object Prontidao {
    fun problema(ctx: Context): String? {
        if (!Licenca.ativa(ctx)) return "Aluguer terminado"
        if (Bot.base(ctx).isEmpty()) return "Servidor do bot não configurado"
        if (!Ussd.temCall(ctx)) return "Falta a permissão de Telefone"
        if (!Ussd.temEstado(ctx)) return "Falta a permissão Estado do telefone"
        if (Ussd.subs(ctx).isEmpty()) return "Nenhum SIM ativo"
        if (Prefs.get(ctx, "codigoDireto").trim().isEmpty() && UssdAccessibilityService.instance == null) {
            return "Acessibilidade desligada: ligue o serviço Autosistema Transfer"
        }
        return null
    }
}

/**
 * O motor: executa UM pedido no SIM certo e diz o que aconteceu.
 * Nunca fala com o bot (isso é com o TransferService), por isso serve também para testes.
 */
object Engine {

    /** Só um envio de cada vez (pedido do bot ou teste manual). */
    val sem = Semaphore(1, true)

    fun validar(p: Pedido): String? {
        if (p.pedidoId.isEmpty()) return "Pedido sem pedidoId"
        if (p.numero.length != 9) return "Número inválido: '${p.numero}'"
        val mb = p.mb.toLongOrNull()
        if (mb == null || mb <= 0) return "Quantidade de MB inválida: '${p.mb}'"
        if (p.sim != "SIM1" && p.sim != "SIM2") return "SIM desconhecido: '${p.sim}'"
        return null
    }

    /** Plano: validação (não há MB; o pacote tem de ter opção no menu). */
    fun validarPlano(ctx: Context, p: Pedido): String? {
        if (p.pedidoId.isEmpty()) return "Pedido sem pedidoId"
        if (p.numero.length != 9) return "Número inválido: '${p.numero}'"
        if (p.sim != "SIM1" && p.sim != "SIM2") return "SIM desconhecido: '${p.sim}'"
        if (p.plano == "saldo") {
            val v = p.custo.toLongOrNull()
            if (v == null || v <= 0) return "Valor de saldo inválido: '${p.custo}'"
            return null
        }
        if (p.plano != "semanal" && p.plano != "mensal") return "Tipo de plano desconhecido: '${p.plano}'"
        if (opcaoPlano(ctx, p) == null) {
            return "Não sei a opção do menu para o pacote de ${p.custo}MT (${p.plano}). Preencha a tabela do ${p.plano} nas Definições (custo=opção) ou indique o código do pacote no .addplano."
        }
        return null
    }

    /** Número da opção do pacote no menu do USSD: a que o bot indicou, ou a da tabela (custo=opção). */
    fun opcaoPlano(ctx: Context, p: Pedido): String? {
        if (p.opcao.isNotEmpty()) return p.opcao
        val mensal = p.plano == "mensal"
        val tabela = Prefs.get(ctx, if (mensal) "tabelaMensal" else "tabelaSemanal", if (mensal) Def.TABELA_MENSAL else Def.TABELA_SEMANAL)
        for (l in tabela.lines()) {
            val partes = l.split("=")
            if (partes.size == 2 && partes[0].trim() == p.custo) {
                val o = partes[1].trim().filter { it.isDigit() }
                return if (o.isEmpty()) null else o
            }
        }
        return null
    }

    fun executar(ctx: Context, p: Pedido, ensaio: Boolean): Resultado {
        val slot = Ussd.slotDe(p.sim)
        val plano = p.plano.isNotEmpty()
        val opcao = if (plano) (opcaoPlano(ctx, p) ?: "") else ""
        val saldoEnv = p.plano == "saldo"
        val subst = { s: String -> s.replace("{numero}", p.numero).replace("{mb}", p.mb).replace("{opcao}", opcao).replace("{valor}", p.custo) }
        val codigo = subst(if (saldoEnv) Prefs.get(ctx, "codigoEnvSaldo", Def.CODIGO_ENVSALDO).trim() else if (plano) Prefs.get(ctx, "codigo", Def.CODIGO).trim() else Prefs.get(ctx, "codigoMB", Def.CODIGO_MB).trim())
        val direto = if (plano) "" else subst(Prefs.get(ctx, "codigoDireto").trim())
        val brutos = if (saldoEnv) {
            Prefs.get(ctx, "passosEnvSaldo", Def.PASSOS_ENVSALDO)
        } else if (plano) {
            if (p.plano == "mensal") Prefs.get(ctx, "passosMensal", Def.PASSOS_MENSAL) else Prefs.get(ctx, "passosSemanal", Def.PASSOS_SEMANAL)
        } else {
            Prefs.get(ctx, if (slot == 1) "passosSim2" else "passosSim1")
        }
        val passos = brutos.lines().map { subst(it.trim()) }.filter { it.isNotEmpty() }
        val esperaS = (Prefs.get(ctx, "timeout", Def.TIMEOUT).trim().toLongOrNull() ?: 30L).coerceIn(8L, 120L)

        val ecra = ligarEcra(ctx)
        try {
            // liga o ecrã (já feito acima) e desbloqueia, se possível; com PIN/padrão avisa em vez de falhar
            val svcDesb = UssdAccessibilityService.instance
            val km = ctx.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
            if (km.isKeyguardLocked) {
                Reg.log(ctx, "🔒 Telefone bloqueado: a tentar desbloquear")
                val ok = svcDesb?.desbloquear() ?: false
                if (!ok) {
                    return Resultado(
                        Tipo.AVISO,
                        "O telefone está bloqueado e não consegui desbloquear (só consigo com o bloqueio 'Deslizar' ou 'Nenhum'; com PIN, padrão ou impressão digital não). Desbloqueie o telefone e use .reabrir"
                    )
                }
                Reg.log(ctx, "🔓 Desbloqueado")
                Thread.sleep(150)
            }
            return if (direto.isNotEmpty()) executarDireto(ctx, direto, slot, esperaS, ensaio)
            else executarInterativo(
                ctx, codigo, passos, slot, esperaS, ensaio,
                if (plano) 0L else (p.mb.toLongOrNull() ?: 0L),    // plano: não há MB para conferir
                if (saldoEnv) Prefs.get(ctx, "palavrasOkEnvSaldo", Def.OK_ENVSALDO) else if (plano) Def.OK_PLANO + "\n" + Prefs.get(ctx, "palavrasOkPlano") else ""
            )
        } finally {
            try {
                if (ecra != null && ecra.isHeld) ecra.release()
            } catch (e: Exception) {
            }
        }
    }

    /** O USSD recusou por limite de envios do SIM ("Atingiste o limite...")? Nada saiu, por isso o pedido pode ir para o outro SIM. */
    fun limiteAtingido(ctx: Context, texto: String): Boolean {
        val t = Txt.norm(texto)
        if (Txt.lista(Prefs.get(ctx, "palavrasLimite", "").ifBlank { Def.LIMITE }).any { t.contains(it) }) return true
        return t.contains("limite") && listOf("atingi", "excedeu", "exced", "esgot", "diario", "maximo", "diaria").any { t.contains(it) }
    }

    /** Executa e, se o USSD travou ANTES de enviar o passo final, recomeça do zero (até "tentativas"). */
    fun executarComRepeticao(ctx: Context, p: Pedido): Resultado {
        val max = (Prefs.get(ctx, "tentativas", Def.TENTATIVAS).trim().toIntOrNull() ?: 2).coerceIn(1, 3)
        val inicio = System.currentTimeMillis()
        var n = 1
        var r = executar(ctx, p, false)
        while (r.tipo == Tipo.FALHA && r.repetir && !limiteAtingido(ctx, r.texto) && n < max && System.currentTimeMillis() - inicio < 100_000L) {
            Reg.log(ctx, "🔁 ${p.pedidoId}: travou antes de enviar (${r.texto.replace("\n", " ").take(90)}). A recomeçar, tentativa ${n + 1}/$max")
            Thread.sleep(3000)
            n++
            r = executar(ctx, p, false)
        }
        return if (n > 1) Resultado(r.tipo, "(tentativa $n/$max) ${r.texto}", false, r.saldoAntes, r.enviouTudo) else r
    }

    // ---------- ler os MB disponíveis no ecrã do USSD ----------
    private val MB_RE = Regex("(\\d[\\d.,]*)\\s*(kb|mb|gb)\\b")

    private fun numero(s0: String): Double? {
        var s = s0.trim().trimEnd('.', ',')
        val p = s.lastIndexOf('.')
        val v = s.lastIndexOf(',')
        s = when {
            p >= 0 && v >= 0 -> if (p > v) s.replace(",", "") else s.replace(".", "").replace(',', '.')
            v >= 0 -> if (s.count { it == ',' } == 1 && s.length - v - 1 != 3) s.replace(',', '.') else s.replace(",", "")
            p >= 0 -> if (s.count { it == '.' } == 1 && s.length - p - 1 != 3) s else s.replace(".", "")
            else -> s
        }
        return s.toDoubleOrNull()
    }

    /** Devolve os MB que o ecrã diz que o SIM tem (primeiro valor com MB/GB/KB; se houver "texto antes", o primeiro depois dele). */
    fun saldoMB(texto: String, antes: String): Double? {
        var t = Txt.norm(texto)
        val a = Txt.norm(antes).trim()
        if (a.isNotEmpty()) {
            val i = t.indexOf(a)
            if (i < 0) return null
            t = t.substring(i + a.length)
        }
        val m = MB_RE.find(t) ?: return null
        val n = numero(m.groupValues[1]) ?: return null
        return when (m.groupValues[2]) {
            "gb" -> n * 1024.0
            "kb" -> n / 1024.0
            else -> n
        }
    }

    private val TRANSIENTE = listOf(
        "problema de conexao", "problema de ligacao", "connection problem", "tente novamente",
        "try again", "servico indisponivel", "service unavailable", "timeout", "tempo esgotado"
    )

    @Suppress("DEPRECATION")
    private fun ligarEcra(ctx: Context): PowerManager.WakeLock? = try {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val w = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "autosistema:pedido")
        w.acquire(3 * 60 * 1000L)
        w
    } catch (e: Exception) {
        null
    }

    /**
     * Consulta por menu de USSD (ex.: código + respostas, uma por linha). Lê cada ecrã e devolve o primeiro texto
     * em que `procura` encontrar um valor (ex.: o número do cartão). Não envia nada que gaste megas.
     * Devolve Pair(valor ou null, texto do último ecrã visto).
     */
    fun consultaInterativa(
        ctx: Context, codigo: String, passos: List<String>, slot: Int, esperaS: Long,
        soNoFim: Boolean = false,
        procura: (String) -> String?
    ): Pair<String?, String> {
        val svc = UssdAccessibilityService.instance
            ?: return Pair(null, "Serviço de acessibilidade desligado")
        val ecra = ligarEcra(ctx)
        try {
            for (i in 0 until 3) {
                val velho = svc.ler() ?: break
                svc.fechar(velho)
                Thread.sleep(700)
            }
            val erro = Ussd.discar(ctx, codigo, slot)
            if (erro != null) return Pair(null, erro)

            var idx = 0
            var viuVazio = true
            var ultimaAss = ""
            var anterior = ""
            var inicio = System.currentTimeMillis()
            var ultimoTexto = ""
            while (true) {
                if (System.currentTimeMillis() - inicio > esperaS * 1000) {
                    svc.fechar(svc.ler())
                    return Pair(null, "Sem resposta do USSD no passo ${idx + 1}. Último ecrã: ${ultimoTexto.take(120)}")
                }
                Thread.sleep(400)
                val d = svc.ler()
                if (d == null) {
                    viuVazio = true
                    anterior = ""
                    continue
                }
                val ass = d.assinatura
                val estavel = ass == anterior
                anterior = ass
                if (!estavel) continue
                if (ass == ultimaAss && !viuVazio) continue

                ultimoTexto = d.texto
                Reg.log(ctx, "📟 USSD consulta (${d.pacote}): ${d.texto.replace("\n", " ").take(200)}")
                val achado = if (soNoFim && idx < passos.size && d.input != null) null else procura(d.texto)
                if (achado != null) {
                    svc.fechar(d)
                    Thread.sleep(500)
                    return Pair(achado, d.texto)
                }
                val terminal = d.input == null || idx >= passos.size
                if (terminal) {
                    svc.fechar(d)
                    Thread.sleep(500)
                    return Pair(null, d.texto)
                }
                if (!svc.escrever(d, passos[idx])) {
                    svc.fechar(d)
                    return Pair(null, "Não consegui escrever no campo do USSD (passo ${idx + 1})")
                }
                if (!svc.clicarEnviar(d)) {
                    svc.fechar(d)
                    return Pair(null, "Não encontrei o botão Enviar do USSD (passo ${idx + 1})")
                }
                idx++
                ultimaAss = ass
                viuVazio = false
                anterior = ""
                inicio = System.currentTimeMillis()
            }
        } finally {
            try {
                if (ecra != null && ecra.isHeld) ecra.release()
            } catch (e: Exception) {
            }
        }
    }

    private fun executarDireto(ctx: Context, codigo: String, slot: Int, esperaS: Long, ensaio: Boolean): Resultado {
        if (ensaio) {
            return Resultado(Tipo.ENSAIO, "Ensaio: no modo direto não se envia nada. O código seria $codigo no SIM${slot + 1}")
        }
        Reg.log(ctx, "📟 USSD direto: $codigo (SIM${slot + 1})")
        val r = Ussd.direto(ctx, codigo, slot, esperaS * 1000)
        Reg.log(ctx, "📟 Resposta: ${r.texto.replace("\n", " ").take(200)}")
        if (r.semResposta) return Resultado(Tipo.INCERTO, "Sem resposta do USSD direto")
        if (!r.recebeu) return Resultado(Tipo.FALHA, r.texto)
        return avaliar(ctx, r.texto, true)
    }

    private fun executarInterativo(
        ctx: Context, codigo: String, passos: List<String>, slot: Int, esperaS: Long, ensaio: Boolean, mbPedido: Long,
        okExtra: String = ""
    ): Resultado {
        val svc = UssdAccessibilityService.instance
            ?: return Resultado(Tipo.FALHA, "Serviço de acessibilidade desligado")
        if (passos.isEmpty()) return Resultado(Tipo.FALHA, "Não há respostas configuradas para o SIM${slot + 1}")

        // se ficou um diálogo antigo aberto, fecha-o primeiro
        for (i in 0 until 3) {
            val velho = svc.ler() ?: break
            svc.fechar(velho)
            Thread.sleep(700)
        }

        val erro = Ussd.discar(ctx, codigo, slot)
        if (erro != null) return Resultado(Tipo.FALHA, erro, true)

        val lerApos = Prefs.get(ctx, "lerSaldoApos", Def.LER_APOS).trim().toIntOrNull() ?: 0
        val antesSaldo = Prefs.get(ctx, "labelSaldo")
        val exigirSaldo = Prefs.get(ctx, "exigirSaldo") == "1"
        var saldoVerificado = false
        var saldoAntesLido: Double? = null

        var idx = 0                 // quantas respostas já enviámos
        var viuVazio = true         // o ecrã ficou sem diálogo desde a última ação?
        var ultimaAss = ""          // diálogo que já tratámos
        var anterior = ""           // o que se via há 400 ms (para só agir quando está estável)
        var inicio = System.currentTimeMillis()

        while (true) {
            if (System.currentTimeMillis() - inicio > esperaS * 1000) {
                svc.fechar(svc.ler())
                return if (idx >= passos.size) {
                    Resultado(Tipo.INCERTO, "Sem resposta final do USSD depois de enviar o último passo", false, saldoAntesLido, true)
                } else {
                    Resultado(
                        Tipo.FALHA,
                        "Sem resposta do USSD no passo ${idx + 1} (último pacote visto: ${Estado.ultimoPacote.ifEmpty { "nenhum" }})",
                        true
                    )
                }
            }
            Thread.sleep(400)

            val d = svc.ler()
            if (d == null) {
                viuVazio = true
                anterior = ""
                continue
            }
            val ass = d.assinatura
            val estavel = ass == anterior
            anterior = ass
            if (!estavel) continue
            if (ass == ultimaAss && !viuVazio) continue   // é o mesmo diálogo que já tratámos

            // ---------- diálogo novo e estável ----------
            Reg.log(ctx, "📟 USSD (${d.pacote}): ${d.texto.replace("\n", " ").take(200)}")
            val terminal = d.input == null || idx >= passos.size

            if (!terminal) {
                // 🔎 antes de gastar megas: o SIM tem os MB que o pedido precisa?
                if (!saldoVerificado && lerApos > 0 && idx == lerApos && mbPedido > 0) {
                    saldoVerificado = true
                    val disp = saldoMB(d.texto, antesSaldo)
                    if (disp == null) {
                        Reg.log(ctx, "⚠️ Não consegui ler os MB disponíveis no ecrã do USSD")
                        if (exigirSaldo) {
                            svc.fechar(d)
                            return Resultado(Tipo.AVISO, "Não consegui ler os megas disponíveis no ecrã do USSD (SIM${slot + 1}): ${d.texto.replace("\n", " ").take(120)}")
                        }
                    } else {
                        saldoAntesLido = disp
                        Saldo.lido(ctx, "SIM${slot + 1}", disp, d.texto)
                        Reg.log(ctx, "🔎 SIM${slot + 1} tem ${disp.toLong()} MB; o pedido precisa de $mbPedido MB")
                        if (disp < mbPedido.toDouble()) {
                            svc.fechar(d)
                            return Resultado(Tipo.AVISO, "Megas insuficientes no SIM${slot + 1}: tem ${disp.toLong()} MB e o pedido precisa de $mbPedido MB")
                        }
                    }
                }
                if (ensaio && idx == passos.size - 1) {
                    svc.fechar(d)
                    return Resultado(
                        Tipo.ENSAIO,
                        "Ensaio OK: chegou ao último passo SEM o enviar. Ecrã atual: ${d.texto.replace("\n", " ").take(160)}"
                    )
                }
                val valor = passos[idx]
                if (!svc.escrever(d, valor)) {
                    svc.fechar(d)
                    return Resultado(Tipo.FALHA, "Não consegui escrever no campo do USSD (passo ${idx + 1})", true)
                }
                if (!svc.clicarEnviar(d)) {
                    svc.fechar(d)
                    return Resultado(Tipo.FALHA, "Não encontrei o botão Enviar do USSD (passo ${idx + 1})", idx < passos.size - 1)
                }
                idx++
                ultimaAss = ass
                viuVazio = false
                anterior = ""
                inicio = System.currentTimeMillis()
            } else {
                val texto = d.texto
                svc.fechar(d)
                Thread.sleep(600)
                val r0 = avaliar(ctx, texto, idx >= passos.size, okExtra)
                return Resultado(r0.tipo, r0.texto, r0.repetir, saldoAntesLido, idx >= passos.size)
            }
        }
    }

    /**
     * Lê a resposta final do USSD.
     *  - só palavras de sucesso            -> OK
     *  - só palavras de erro               -> FALHA
     *  - nenhuma ou as duas                -> se o último passo já tinha sido enviado, INCERTO (os megas podem ter saído:
     *                                         o app NÃO avisa o bot, quem decide é o administrador); senão FALHA (nada saiu).
     */
    fun avaliar(ctx: Context, texto: String, todosPassosEnviados: Boolean, okExtra: String = ""): Resultado {
        val t = Txt.norm(texto)
        val ok = Txt.lista(Prefs.get(ctx, "palavrasOk", Def.OK) + "\n" + okExtra).any { t.contains(it) }
        val er = Txt.lista(Prefs.get(ctx, "palavrasErro", Def.ERRO)).any { t.contains(it) }
        return when {
            ok && !er -> Resultado(Tipo.OK, texto)
            er && !ok -> Resultado(Tipo.FALHA, texto)
            !todosPassosEnviados -> Resultado(Tipo.FALHA, "O USSD terminou antes do fim: $texto", TRANSIENTE.any { t.contains(it) })
            else -> Resultado(Tipo.INCERTO, "Resposta não reconhecida: $texto")
        }
    }
}
