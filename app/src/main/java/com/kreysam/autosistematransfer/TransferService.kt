package com.kreysam.autosistematransfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Fica ligado em segundo plano: pergunta ao bot se há pedido, executa-o e devolve o resultado.
 * Este é o "MacroDroid" que recebe os pedidos do servidor.
 */
class TransferService : Service() {

    companion object {
        /** true enquanto o ciclo de pedidos está a correr. */
        @Volatile
        var vivo = false
    }

    @Volatile
    private var correr = false
    private var fio: Thread? = null
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: android.net.wifi.WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Compat.canal(nm, "transfer", "Transferências", false)
        val n: Notification = Compat.builder(this, "transfer", false)
            .setContentTitle("Autosistema Transfer")
            .setContentText("A aguardar pedidos do bot")
            .setSmallIcon(R.drawable.ic_stat)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(1, n)
        }

        try {
            if (cpu == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                val w = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "autosistema:servico")
                w.setReferenceCounted(false)
                w.acquire()
                cpu = w
            }
        } catch (e: Exception) {
        }

        try {
            if (wifi == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                @Suppress("DEPRECATION")
                val l = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "autosistema:wifi")
                l.setReferenceCounted(false)
                l.acquire()
                wifi = l
            }
        } catch (e: Exception) {
        }

        if (fio?.isAlive != true) {
            correr = true
            val t = Thread { laco() }
            t.isDaemon = true
            t.start()
            fio = t
        }
        return START_STICKY
    }

    override fun onDestroy() {
        correr = false
        fio?.interrupt()
        try {
            val w = cpu
            if (w != null && w.isHeld) w.release()
        } catch (e: Exception) {
        }
        cpu = null
        try {
            val l = wifi
            if (l != null && l.isHeld) l.release()
        } catch (e: Exception) {
        }
        wifi = null
        super.onDestroy()
    }

    private fun intervaloMs(ctx: Context): Long {
        val s = Prefs.get(ctx, "intervalo", Def.INTERVALO).trim().toLongOrNull() ?: 3L
        return s.coerceIn(1L, 30L) * 1000L
    }

    private fun laco() {
        vivo = true
        try {
            lacoInterno()
        } finally {
            vivo = false
        }
    }

    private fun lacoInterno() {
        val ctx = applicationContext
        recuperarMeio(ctx)
        var parado = ""
        while (correr) {
            var espera = intervaloMs(ctx)
            try {
                Acess.religar(ctx)
                Numeros.verificarTroca(ctx)
                Bot.enviarSaida(ctx)
                if (Prefs.get(ctx, "ativo", "0") == "1") {
                    val problema = Prontidao.problema(ctx)
                    if (problema != null) {
                        if (problema != parado) {
                            Reg.log(ctx, "⏸️ Parado: $problema")
                            Avisos.mostrar(ctx, "Autosistema Transfer parado", "$problema. Não está a receber pedidos.")
                        }
                        parado = problema
                        Bot.ping(ctx, problema)          // o bot fica a saber porquê e avisa o grupo admin
                    } else {
                        if (parado.isNotEmpty()) Reg.log(ctx, "▶️ Pronto para receber pedidos")
                        parado = ""
                        val (resp, pedido) = Bot.proximo(ctx)
                        if (resp.code in 200..299) {
                            Estado.online = System.currentTimeMillis()
                            Estado.ultimoErroRede = ""
                            Estado.semBotDesde = 0L
                            Estado.avisouSemBot = false
                            avisarBateria(ctx)
                            if (Bot.comandos.isNotEmpty()) {
                                val cs = Bot.comandos
                                Bot.comandos = emptyList()
                                Comandos.executar(ctx, cs)
                            }
                            if (pedido != null) {
                                tratar(ctx, pedido)
                                espera = 500L
                            }
                        } else {
                            val msg = "${resp.code} ${resp.body.take(80)}"
                            if (msg != Estado.ultimoErroRede) Reg.log(ctx, "⚠️ Bot: $msg ${Rede.diag(ctx)}")
                            Estado.ultimoErroRede = msg
                            val agoraMs = System.currentTimeMillis()
                            if (Estado.semBotDesde == 0L) Estado.semBotDesde = agoraMs
                            if (!Estado.avisouSemBot && agoraMs - Estado.semBotDesde > 3 * 60 * 1000L) {
                                Estado.avisouSemBot = true
                                Avisos.mostrar(ctx, "Sem ligação ao bot", "Há mais de 3 minutos que o bot não responde ($msg). Verifique a internet do telefone.")
                            }
                            espera = maxOf(espera, 5000L)
                        }
                    }
                }
            } catch (e: InterruptedException) {
                return
            } catch (e: Exception) {
                Reg.log(ctx, "Erro: ${e.message}")
            } catch (e: Throwable) {
                Reg.log(ctx, "Erro grave: ${e.javaClass.simpleName} ${e.message}")
            }
            try {
                Thread.sleep(espera)
            } catch (e: InterruptedException) {
                return
            }
        }
    }

    /** Aviso no próprio telefone quando a bateria está a acabar (o bot também avisa o grupo admin). */
    private fun avisarBateria(ctx: Context) {
        val n = Bat.nivel(ctx)
        if (n in 0..15 && !Bat.carregando(ctx)) {
            if (!Estado.avisouBateria) {
                Estado.avisouBateria = true
                Avisos.mostrar(ctx, "Bateria baixa", "Só tem $n% e não está a carregar. Ligue o carregador.")
            }
        } else if (n > 25 || Bat.carregando(ctx)) {
            Estado.avisouBateria = false
        }
    }

    /** Se a app parou a meio de um pedido, NUNCA o repete sozinha (podia enviar megas a dobrar). */
    private fun recuperarMeio(ctx: Context) {
        val a = Prefs.get(ctx, "atual")
        if (a.isNotEmpty()) {
            Prefs.set(ctx, "atual", "")
            Hist.add(ctx, a, "", "", "", "", "meio", "A app parou a meio deste pedido. Não foi repetido.", "nao")
            Reg.log(ctx, "⚠️ O pedido $a ficou a meio quando a app parou. NÃO foi repetido: veja no telemóvel se os megas saíram.")
            Avisos.mostrar(ctx, "Pedido a meio", "O pedido $a ficou a meio. Confirme se os megas saíram e use .reabrir no bot só se NÃO saíram.")
        }
    }

    /** Anti-duplicado: o mesmo pedido que já saiu (ou pode ter saído) nunca é executado outra vez. */
    private fun duplicado(ctx: Context, p: Pedido): Boolean {
        val ant = Hist.anterior(ctx, p.pedidoId)
        if (ant.isEmpty()) return false
        if (ant == "ok") {
            Hist.add(ctx, p.pedidoId, p.numero, p.mb, p.sim, p.cliente, "aviso", "Duplicado: este pedido já tinha sido enviado. Não repeti; só confirmei ao bot.", "pendente")
            Bot.agendar(ctx, "finalizado", p, "")
            Reg.log(ctx, "🔁 ${p.pedidoId} duplicado: já estava enviado. Não repeti, confirmei outra vez ao bot.")
        } else {
            Hist.add(ctx, p.pedidoId, p.numero, p.mb, p.sim, p.cliente, "aviso", "Duplicado: o pedido anterior ficou incerto/a meio. Não repeti por segurança.", "nao")
            Reg.log(ctx, "🔁 ${p.pedidoId} duplicado: o anterior ficou incerto. NÃO repeti. Confirme no telemóvel.")
            Avisos.mostrar(ctx, "Pedido repetido bloqueado", "O pedido ${p.pedidoId} chegou outra vez mas o anterior ficou incerto. Não repeti; confirme se os megas saíram.")
        }
        return true
    }

    /** 📅 Ativação do pacote de um plano semanal/mensal (paga com crédito). Avisa o bot em /pacote-ok ou /pacote-falha. */
    private fun tratarPlano(ctx: Context, p: Pedido) {
        val hid = p.pedidoId + "~pacote"     // o mesmo pedido volta depois como envio de megas: o histórico do pacote é separado
        val ant = Hist.anterior(ctx, hid)
        if (ant == "ok") {
            Hist.add(ctx, hid, p.numero, p.mb, p.sim, p.cliente, "aviso", "Duplicado: o pacote já tinha sido ativado. Só confirmei ao bot.", "pendente")
            Bot.agendar(ctx, "pacoteok", p, "")
            Reg.log(ctx, "🔁 ${p.pedidoId} (plano) duplicado: o pacote já estava ativado. Não repeti, confirmei outra vez ao bot.")
            return
        }
        if (ant.isNotEmpty()) {
            Hist.add(ctx, hid, p.numero, p.mb, p.sim, p.cliente, "aviso", "Duplicado: a ativação anterior ficou incerta. Não repeti por segurança.", "nao")
            Reg.log(ctx, "🔁 ${p.pedidoId} (plano) duplicado: a ativação anterior ficou incerta. NÃO repeti. Confirme no telemóvel.")
            Avisos.mostrar(ctx, "Plano repetido bloqueado", "O pedido ${p.pedidoId} chegou outra vez mas a ativação anterior ficou incerta. Não repeti; confirme se o pacote foi ativado.")
            return
        }
        Engine.sem.acquire()
        try {
            Reg.log(ctx, if (p.plano == "saldo") "💳 Saldo ${p.pedidoId}: ${p.custo}MT → ${p.numero} (${p.sim})" else "📅 Plano ${p.plano} ${p.pedidoId}: pacote de ${p.mb}MB (${p.custo}MT em crédito) → ${p.numero} (${p.sim})")
            Estado.emCurso = "${p.pedidoId} · plano ${p.plano} → ${p.numero} (${p.sim})"
            Prefs.set(ctx, "atual", hid)

            val invalido = Engine.validarPlano(ctx, p)
            val r = if (invalido != null) Resultado(Tipo.FALHA, invalido) else Engine.executarComRepeticao(ctx, p)

            when (r.tipo) {
                Tipo.OK -> {
                    Hist.add(ctx, hid, p.numero, p.mb, p.sim, p.cliente, "ok", r.texto, "pendente")
                    Bot.agendar(ctx, "pacoteok", p, "")
                    Voz.falar(ctx, if (p.plano == "saldo") "Saldo enviado" else "Pacote ${p.plano} ativado")
                    Reg.log(ctx, "✅ ${p.pedidoId} (plano): ${r.texto.replace("\n", " ").take(160)}")
                    Prefs.set(ctx, "ultimoResultado", "✅ ${p.pedidoId} · plano ${p.plano} → ${p.numero}")
                }
                Tipo.FALHA -> {
                    Hist.add(ctx, hid, p.numero, p.mb, p.sim, p.cliente, "falha", r.texto, "pendente")
                    Bot.agendar(ctx, "pacotefalha", p, r.texto)
                    Voz.falar(ctx, if (p.plano == "saldo") "Falha ao enviar saldo" else "Falha ao ativar o pacote ${p.plano}")
                    Reg.log(ctx, "❌ ${p.pedidoId} (plano): ${r.texto.replace("\n", " ").take(200)}")
                    Prefs.set(ctx, "ultimoResultado", "❌ ${p.pedidoId} · plano · ${r.texto.take(80)}")
                }
                Tipo.AVISO -> {
                    Hist.add(ctx, hid, p.numero, p.mb, p.sim, p.cliente, "aviso", r.texto, "pendente")
                    Bot.agendar(ctx, "aviso", p, r.texto)
                    Reg.log(ctx, "⚠️ ${p.pedidoId} (plano): ${r.texto.replace("\n", " ").take(200)} — não ativei nada; avisei o grupo admin.")
                    Prefs.set(ctx, "ultimoResultado", "⚠️ ${p.pedidoId} · plano · ${r.texto.take(80)}")
                    Avisos.mostrar(ctx, "Plano em espera", "Pedido ${p.pedidoId} (plano ${p.plano} → ${p.numero}): ${r.texto}")
                }
                else -> {
                    Hist.add(ctx, hid, p.numero, p.mb, p.sim, p.cliente, "incerto", r.texto, "nao")
                    Reg.log(ctx, "❓ ${p.pedidoId} (plano) INCERTO: ${r.texto.replace("\n", " ").take(200)} — NÃO avisei o bot. Confirme no telemóvel.")
                    Prefs.set(ctx, "ultimoResultado", "❓ ${p.pedidoId} plano incerto")
                    Voz.falar(ctx, "Atenção. Ativação de plano incerta. Confirme no telefone")
                    Avisos.mostrar(ctx, "Plano incerto: confirme", "Pedido ${p.pedidoId} (plano ${p.plano} → ${p.numero}). Não sei se o pacote foi ativado, por isso não avisei o bot. O bot vai alertar o grupo admin passados 5 minutos.")
                }
            }
        } finally {
            Estado.emCurso = ""
            Prefs.set(ctx, "atual", "")
            Engine.sem.release()
        }
        Bot.enviarSaida(ctx)
    }

    private fun tratar(ctx: Context, p: Pedido) {
        if (p.plano.isNotEmpty()) { tratarPlano(ctx, p); return }
        if (duplicado(ctx, p)) return
        Engine.sem.acquire()
        try {
            Reg.log(ctx, "📥 Pedido ${p.pedidoId}: ${p.mb}MB → ${p.numero} (${p.sim})")
            Estado.emCurso = "${p.pedidoId} · ${p.mb}MB → ${p.numero} (${p.sim})"
            Prefs.set(ctx, "atual", p.pedidoId)

            val invalido = Engine.validar(p)
            var r = if (invalido != null) Resultado(Tipo.FALHA, invalido) else Engine.executarComRepeticao(ctx, p)

            // 🛡️ Bug da Vodacom: os megas saem mas o ecrã diz "Transferencia de megas nao permitida... minimo de 0 MB".
            // O app já conferiu os MB do SIM antes de enviar (se não chegassem, nem enviava) e chegou ao último passo:
            // com esse texto, os megas SAÍRAM. Qualquer outra falha continua a ser falha.
            var bug = false
            // Basta a mensagem da Vodacom estar na lista "Palavras do bug" das Definições (e o app não ter visto que o SIM
            // tinha poucos MB: nesse caso nem chegava a enviar). Os MB do SIM são conferidos ANTES de enviar.
            if ((r.tipo == Tipo.FALHA || r.tipo == Tipo.INCERTO) &&
                (r.saldoAntes == null || r.saldoAntes!! >= (p.mb.toLongOrNull() ?: Long.MAX_VALUE).toDouble()) &&
                Prefs.get(ctx, "detetarBug", "1") != "0") {
                val t = Txt.norm(r.texto)
                if (Txt.lista(Prefs.get(ctx, "palavrasBug", Def.BUG)).any { t.contains(it) }) {
                    bug = true
                    Reg.log(ctx, "🛡️ ${p.pedidoId}: mensagem de bug da Vodacom reconhecida (MB antes: ${r.saldoAntes?.toLong() ?: "não lidos"})")
                    r = Resultado(Tipo.OK, "⚠️ Bug da Vodacom: o USSD disse \"${r.texto.replace("\n", " ").take(90)}\", mas os megas foram enviados (os MB do SIM já tinham sido conferidos).")
                }
            }

            // 🚦 Limite de envios do SIM atingido: nada saiu. Não é falha: o bot põe o limite deste SIM a 0 e manda o pedido pelo outro cartão.
            val limiteHit = !bug && (r.tipo == Tipo.FALHA || r.tipo == Tipo.INCERTO) && Prefs.get(ctx, "detetarLimite", "1") != "0" && Engine.limiteAtingido(ctx, r.texto)
            if (limiteHit) {
                Hist.add(ctx, p.pedidoId, p.numero, p.mb, p.sim, p.cliente, "aviso", "Limite atingido no ${p.sim}: ${r.texto}", "pendente")
                Bot.agendar(ctx, "limite", p, r.texto)
                Voz.falar(ctx, "Limite atingido no ${p.sim}. A mudar de cartão")
                Reg.log(ctx, "🚦 ${p.pedidoId}: limite atingido no ${p.sim} (${r.texto.replace("\n", " ").take(120)}). Não é falha: avisei o bot para pôr o limite a 0 e usar o outro SIM.")
                Prefs.set(ctx, "ultimoResultado", "🚦 ${p.pedidoId} · limite do ${p.sim} atingido → outro SIM")
            }

            when (if (limiteHit) null else r.tipo) {
                null -> {}   // limite atingido: já tratado acima (não é falha)
                Tipo.OK -> {
                    Hist.add(ctx, p.pedidoId, p.numero, p.mb, p.sim, p.cliente, "ok", r.texto, "pendente")
                    Bot.agendar(ctx, if (bug) "bug" else "finalizado", p, "")
                    Saldo.confirmar(ctx, p.sim, p.mb.toLongOrNull() ?: 0L)
                    Voz.falar(ctx, if (bug) "${p.mb} megabytes enviados, com aviso da Vodacom" else "${p.mb} megabytes enviados com sucesso")
                    Reg.log(ctx, "✅ ${p.pedidoId}: ${r.texto.replace("\n", " ").take(160)}")
                    Prefs.set(ctx, "ultimoResultado", "✅ ${p.pedidoId} · ${p.mb}MB → ${p.numero}")
                }
                Tipo.FALHA -> {
                    Hist.add(ctx, p.pedidoId, p.numero, p.mb, p.sim, p.cliente, "falha", r.texto, "pendente")
                    Bot.agendar(ctx, "falha", p, r.texto)
                    Voz.falar(ctx, "Falha ao enviar ${p.mb} megabytes")
                    Reg.log(ctx, "❌ ${p.pedidoId}: ${r.texto.replace("\n", " ").take(200)}")
                    Prefs.set(ctx, "ultimoResultado", "❌ ${p.pedidoId} · ${r.texto.take(80)}")
                }
                Tipo.AVISO -> {
                    Hist.add(ctx, p.pedidoId, p.numero, p.mb, p.sim, p.cliente, "aviso", r.texto, "pendente")
                    Bot.agendar(ctx, "aviso", p, r.texto)
                    Voz.falar(ctx, "Atenção. Pedido de ${p.mb} megabytes em espera")
                    Reg.log(ctx, "⚠️ ${p.pedidoId}: ${r.texto.replace("\n", " ").take(200)} — não enviei nada e NÃO marquei falha; avisei o grupo admin.")
                    Prefs.set(ctx, "ultimoResultado", "⚠️ ${p.pedidoId} · ${r.texto.take(80)}")
                    Avisos.mostrar(ctx, "Pedido em espera", "Pedido ${p.pedidoId} (${p.mb}MB → ${p.numero}): ${r.texto}")
                }
                else -> {
                    Hist.add(ctx, p.pedidoId, p.numero, p.mb, p.sim, p.cliente, "incerto", r.texto, "nao")
                    Reg.log(ctx, "❓ ${p.pedidoId} INCERTO: ${r.texto.replace("\n", " ").take(200)} — NÃO avisei o bot. Confirme no telemóvel.")
                    Prefs.set(ctx, "ultimoResultado", "❓ ${p.pedidoId} incerto")
                    Voz.falar(ctx, "Atenção. Pedido de ${p.mb} megabytes incerto. Confirme no telefone")
                    Avisos.mostrar(
                        ctx, "Pedido incerto: confirme",
                        "Pedido ${p.pedidoId} (${p.mb}MB → ${p.numero}). Não sei se os megas saíram, por isso não avisei o bot. O bot vai alertar o grupo admin passados 3 minutos."
                    )
                }
            }
        } finally {
            Estado.emCurso = ""
            Prefs.set(ctx, "atual", "")
            Engine.sem.release()
        }
        Bot.enviarSaida(ctx)
    }
}
