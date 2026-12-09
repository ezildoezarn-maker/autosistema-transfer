package com.kreysam.autosistematransfer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Configuração guardada no telemóvel. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    /** Valor gravado; se nunca foi gravado, o padrão de fábrica da chave (Def.PADRAO); senão d. */
    fun get(c: Context, k: String, d: String = ""): String = sp(c).getString(k, null) ?: Def.PADRAO[k] ?: d
    fun set(c: Context, k: String, v: String) = sp(c).edit().putString(k, v).apply()
}

/** Valores de fábrica. */
object Def {
    const val TELEFONE = "3"
    const val INTERVALO = "1"
    const val CODIGO = "*162#"          // planos semanal/mensal (continuam por aqui)
    // 📲 Envio de MB (Vodacom, menu novo): *111# → 5 → 7 → 2 → (ecrã com os MB disponíveis) → MB → número → Ok
    const val CODIGO_MB = "*111#"
    const val PASSOS_ANTIGO = "8\n2\n{mb}\n{numero}\nOk"
    const val PASSOS = "5\n7\n2\n{mb}\n{numero}\nOk"
    const val PASSOS_SIM2 = PASSOS
    const val TIMEOUT = "50"
    const val LER_APOS = "3"      // depois de enviar este nº de respostas, o ecrã mostra os MB disponíveis (0 = não verificar)
    const val TENTATIVAS = "2"
    // 📅 Planos (pacote semanal/mensal pago com crédito). *162# → 4 (semanal) ou 5 (mensal) → pacote → 2 (crédito) → 2 (outro número) → número → 1 (confirmar)
    // resposta final da Vodacom quando o pacote do plano foi ativado: "O numero ... recebeu uma oferta de dados semanal com 3482MB validos ate ..."
    const val OK_PLANO = "recebeu uma oferta de dados semanal\nrecebeu uma oferta de dados mensal\nrecebeu uma oferta de dados"
    const val PASSOS_SEMANAL = "4\n{opcao}\n2\n2\n{numero}\n1"
    const val PASSOS_MENSAL = "5\n{opcao}\n2\n2\n{numero}\n1"
    // custo em crédito = nº da opção no menu (uma por linha). Semanal e mensal são os dos ecrãs do USSD.
    // 💳 Enviar SALDO (crédito) a um número: *111# → 11 (Serviços) → 4 (Transferir Crédito) → "valor ESPAÇO número"
    const val LIMITE = "limite atingido\natingiste limite\natingiste limite de 10 transferencias diarias"
    const val CODIGO_ENVSALDO = "*111#"
    const val PASSOS_ENVSALDO = "11\n4\n{valor} {numero}"
    const val OK_ENVSALDO = "sucesso\nefectuad\nefetuad\nconcluid\ntransferiste\ntransferido\nenviaste\nrealizad\nrecebeu"
    const val TABELA_SEMANAL = "30=1\n50=2\n75=3\n100=4\n150=5\n200=6\n300=7"
    const val TABELA_MENSAL = "100=1\n120=2\n200=3\n300=4\n500=5\n1000=6\n1500=7\n2000=8\n2500=9"    // nº total de tentativas quando o USSD trava ANTES do passo final

    // Comparação sem maiúsculas e sem acentos. Basta UMA palavra aparecer.
    const val OK = "sucesso\nsuccess\nefectuad\nefetuad\nconcluid\ntransferiste\nenviaste\nfoi enviado\nrealizada\nválido por"
    // Texto do bug da Vodacom (os megas SAEM mas o ecrã diz que não): uma frase por linha, sem acentos/maiúsculas.
    // (português e inglês: às vezes a Vodacom mostra a mensagem em inglês)
    const val BUG_EN = "data transfer not allowed\ntransfer of data not allowed\nmegabyte transfer not allowed\nmb transfer not allowed\nmust keep a minimum\nkeep a minimum of"
    const val BUG = "transferencia de megas nao permitida\ntranferencia de megas nao permitida\ntens que ficar com um minimo\n" + BUG_EN
    const val ERRO = "insuficiente\nfalhou\nfalha\nerro\ninvalid\nincorrect\nincorret\nnao foi possivel\nnao e possivel\nexcedeu\nindisponivel\ntente novamente\nfailed\nerror\nnao tem\nnao autorizado\nrecusad\nrejeitad"

    /** Tudo o que o dono já usa: um telefone novo/instalação nova já vem assim. Só servidor, token, nº do telefone e PIN ficam por preencher. */
    val PADRAO: Map<String, String> = mapOf(
        "intervalo" to INTERVALO, "codigo" to CODIGO, "codigoMB" to CODIGO_MB,
        "passosSim1" to PASSOS, "passosSim2" to PASSOS_SIM2,
        "palavrasOk" to OK, "palavrasErro" to ERRO, "palavrasBug" to BUG, "palavrasOkPlano" to OK_PLANO,
        "timeout" to TIMEOUT, "lerSaldoApos" to LER_APOS, "exigirSaldo" to "0", "tentativas" to TENTATIVAS,
        "saldoBaixo" to "850", "voz" to "1", "cobrirUssd" to "1",
        // 🔍 Consultar MB: *100# (uma resposta só, sem menu). Consultar número: *111# → 11 → 8 → 1.
        "ussdSaldo1" to "*100#", "passosSaldo1" to "", "ussdSaldo2" to "*100#", "passosSaldo2" to "",
        "ussdNum1" to "*111#", "passosNum1" to "11\n8\n1", "ussdNum2" to "*111#", "passosNum2" to "11\n8\n1",
        "esperaSims" to "5",      // segundos a esperar entre a consulta de um SIM e a do outro
        "passosSemanal" to PASSOS_SEMANAL, "passosMensal" to PASSOS_MENSAL,
        "tabelaSemanal" to TABELA_SEMANAL, "tabelaMensal" to TABELA_MENSAL,
        "codigoEnvSaldo" to CODIGO_ENVSALDO, "passosEnvSaldo" to PASSOS_ENVSALDO, "palavrasOkEnvSaldo" to OK_ENVSALDO
    )
}

/** Atualização de definições: troca para o menu novo SÓ o que ainda estiver com o valor de fábrica antigo (o que o dono mudou fica). */
object Migra {
    fun correr(ctx: Context) {
        try {
            val sp = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)
            val ver = sp.getString("defVer", "") ?: ""
            if (ver == "4") return
            fun troca(k: String, antigos: List<String>, novo: String) {
                val v = sp.getString(k, null) ?: return
                if (antigos.any { it == v.trim() }) sp.edit().putString(k, novo).apply()
            }
            if (ver != "2" && ver != "3") {
                troca("passosSim1", listOf(Def.PASSOS_ANTIGO), Def.PASSOS)
                troca("passosSim2", listOf(Def.PASSOS_ANTIGO), Def.PASSOS)
                troca("lerSaldoApos", listOf("2"), Def.LER_APOS)
            }
            if (ver != "3") {
            // v3: consultar MB = *100#; consultar número = *111# → 11 → 8 → 1; bug da Vodacom também em inglês
            for (n in listOf("1", "2")) {
                troca("ussdSaldo$n", listOf("*111#", "*155#", "*100#"), "*100#")
                troca("passosSaldo$n", listOf("5\n7\n2", "5\n1"), "")
            }
            troca("ussdNum1", listOf("*125#"), "*111#")
            troca("passosNum1", listOf(""), "11\n8\n1")
            val bug = sp.getString("palavrasBug", null)
            if (bug != null && !bug.contains("must keep a minimum")) {
                sp.edit().putString("palavrasBug", bug.trimEnd() + "\n" + Def.BUG_EN).apply()
            }
            }
            // v4: planos semanal/mensal = *162# (ficou *111# por engano)
            troca("codigo", listOf("*111#"), "*162#")
            sp.edit().putString("defVer", "4").apply()
        } catch (e: Exception) {
        }
    }
}

/** Estado em memória (só para mostrar no ecrã). */
object Estado {
    @Volatile var ultimoPacote: String = ""
    @Volatile var emCurso: String = ""
    @Volatile var online: Long = 0L
    @Volatile var ultimoErroRede: String = ""
    @Volatile var semBotDesde: Long = 0L        // desde quando o bot não responde (0 = responde)
    @Volatile var avisouSemBot: Boolean = false
    @Volatile var avisouBateria: Boolean = false
}

/** Saldo real (MB) de cada SIM: lido no USSD antes de enviar e descontado depois de um envio confirmado. */
object Saldo {
    private val lock = Any()

    fun ler(ctx: Context): org.json.JSONObject = try {
        org.json.JSONObject(Prefs.get(ctx, "saldos", "{}"))
    } catch (e: Exception) {
        org.json.JSONObject()
    }

    private fun limite(ctx: Context): Long = Prefs.get(ctx, "saldoBaixo", "500").trim().toLongOrNull() ?: 500L

    private fun gravar(ctx: Context, sim: String, mb: Double, estimado: Boolean, texto: String = "") {
        val baixo = synchronized(lock) {
            val o = ler(ctx)
            o.put(sim, org.json.JSONObject().put("mb", mb).put("t", System.currentTimeMillis()).put("est", estimado))
            Prefs.set(ctx, "saldos", o.toString())
            val l = limite(ctx)
            l > 0 && mb < l.toDouble()
        }
        val chave = "saldoAv_$sim"
        if (baixo && Prefs.get(ctx, chave) != "1") {
            Prefs.set(ctx, chave, "1")
            Avisos.mostrar(ctx, "Saldo baixo ($sim)", "O $sim tem só ${mb.toLong()} MB. Recarregue para não falharem pedidos.")
        } else if (!baixo) {
            Prefs.set(ctx, chave, "0")
        }
        Bot.agendarSaldo(ctx, sim, mb, estimado, baixo, texto)
    }

    /** Valor lido no ecrã do USSD (exato na altura da leitura). */
    fun lido(ctx: Context, sim: String, mb: Double, texto: String = "") = gravar(ctx, sim, mb, false, texto)

    /** Depois de um envio confirmado: restante = o que foi lido − o que foi enviado (estimado até à próxima leitura). */
    fun confirmar(ctx: Context, sim: String, enviado: Long) {
        if (enviado <= 0) return
        val atual = synchronized(lock) { ler(ctx).optJSONObject(sim)?.optDouble("mb", -1.0) ?: -1.0 }
        if (atual < 0) return
        gravar(ctx, sim, maxOf(0.0, atual - enviado), true)
    }
}

/** Fala os resultados em voz alta (o telefone anuncia cada pedido). Sempre em português. */
object Voz {
    private var tts: android.speech.tts.TextToSpeech? = null
    @Volatile private var pronto = false
    private var pendente: String? = null
    private val lock = Any()
    private val PT = listOf(Locale("pt", "PT"), Locale("pt", "MZ"), Locale("pt", "BR"), Locale("pt"))

    /** Põe o motor em português (língua e, se existir, uma voz portuguesa). Nunca cai para inglês. */
    private fun poerPt(t: android.speech.tts.TextToSpeech): Boolean {
        var ok = false
        for (loc in PT) {
            val r = try { t.setLanguage(loc) } catch (e: Exception) { android.speech.tts.TextToSpeech.ERROR }
            if (r >= android.speech.tts.TextToSpeech.LANG_AVAILABLE) { ok = true; break }
        }
        try {
            val v = t.voices?.filter { it.locale.language == "pt" && !it.isNetworkConnectionRequired }
                ?.sortedBy { if (it.locale.country == "PT") 0 else if (it.locale.country == "MZ") 1 else 2 }?.firstOrNull()
            if (v != null) { t.voice = v; ok = true }
        } catch (e: Exception) {
        }
        return ok
    }

    private fun dizer(ctx: Context, t: android.speech.tts.TextToSpeech, texto: String) {
        if (!poerPt(t)) {
            Reg.log(ctx, "🔇 Voz: o telefone não tem voz em português. Definições → Idioma → Síntese de voz → Google → Instalar dados de voz → Português")
            return   // melhor calar do que falar em inglês
        }
        t.speak(texto, android.speech.tts.TextToSpeech.QUEUE_ADD, null, "v" + System.nanoTime())
    }

    fun falar(ctx: Context, texto: String) {
        if (Prefs.get(ctx, "voz", "1") == "0") return
        try {
            synchronized(lock) {
                if (tts == null) {
                    pendente = texto
                    val ouvir = android.speech.tts.TextToSpeech.OnInitListener { st ->
                        if (st == android.speech.tts.TextToSpeech.SUCCESS) {
                            val t = tts
                            if (t != null) {
                                pronto = true
                                val p = synchronized(lock) { val x = pendente; pendente = null; x }
                                if (p != null) dizer(ctx.applicationContext, t, p)
                            }
                        }
                    }
                    // prefere a Síntese de fala da Google; se não estiver instalada usa a do telefone
                    val google = try { ctx.packageManager.getPackageInfo("com.google.android.tts", 0); true } catch (e: Exception) { false }
                    tts = if (google) android.speech.tts.TextToSpeech(ctx.applicationContext, ouvir, "com.google.android.tts")
                          else android.speech.tts.TextToSpeech(ctx.applicationContext, ouvir)
                } else if (pronto) {
                    tts?.let { dizer(ctx.applicationContext, it, texto) }
                } else {
                    pendente = texto
                }
            }
        } catch (e: Exception) {
        }
    }
}

/** Acessibilidade: se o Android a desligar, o app religa-a sozinho (só se a permissão especial foi dada por ADB). */
object Acess {
    private var ultimaTentativa = 0L

    fun podeReligar(c: Context): Boolean =
        c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    fun religar(c: Context) {
        if (UssdAccessibilityService.instance != null) return
        if (!podeReligar(c)) return
        val agora = System.currentTimeMillis()
        if (agora - ultimaTentativa < 15000L) return
        ultimaTentativa = agora
        try {
            val comp = android.content.ComponentName(c, UssdAccessibilityService::class.java).flattenToString()
            val atual = android.provider.Settings.Secure.getString(c.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            val lista = atual.split(":").filter { it.isNotEmpty() }
            // se já está na lista mas o serviço está parado, tira e volta a pôr para o Android o reiniciar
            if (lista.contains(comp)) {
                android.provider.Settings.Secure.putString(c.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, lista.filter { it != comp }.joinToString(":"))
                Thread.sleep(700)
            }
            val nova = (lista.filter { it != comp } + comp).joinToString(":")
            android.provider.Settings.Secure.putString(c.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, nova)
            android.provider.Settings.Secure.putString(c.contentResolver, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, "1")
            Reg.log(c, "♻️ Acessibilidade estava desligada: religada automaticamente")
        } catch (e: Exception) {
            Reg.log(c, "Não consegui religar a acessibilidade: ${e.message}")
        }
    }
}

/** Diagnóstico da rede: porque é que o Android pode estar a cortar a internet ao app com o ecrã desligado. */
object Rede {
    fun dadosLivres(c: Context): Boolean = try {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        cm.restrictBackgroundStatus != android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    } catch (e: Exception) {
        true
    }

    fun diag(c: Context): String = try {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val pm = c.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val cap = cm.getNetworkCapabilities(cm.activeNetwork)
        val tipo = when {
            cap == null -> "sem rede"
            cap.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            cap.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "dados móveis"
            else -> "outra"
        }
        val net = if (cap != null && cap.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "com internet" else "SEM internet validada"
        "[rede: $tipo, $net · Doze: ${if (pm.isDeviceIdleMode) "SIM" else "não"} · ecrã: ${if (pm.isInteractive) "ligado" else "desligado"} · poupança de dados: ${if (dadosLivres(c)) "não" else "SIM (bloqueia em 2º plano)"} · bateria livre: ${if (pm.isIgnoringBatteryOptimizations(c.packageName)) "sim" else "NÃO"}]"
    } catch (e: Exception) {
        ""
    }
}

/** Bateria do telefone (para avisar o bot e o dono). */
object Bat {
    private fun intent(c: Context): Intent? =
        try { c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (e: Exception) { null }

    fun nivel(c: Context): Int {
        val i = intent(c) ?: return -1
        val l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val m = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (l < 0 || m <= 0) -1 else (l * 100 / m)
    }

    fun carregando(c: Context): Boolean {
        val i = intent(c) ?: return false
        return i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }
}

object Txt {
    private val marcas = Regex("\\p{Mn}+")

    /** minúsculas e sem acentos */
    fun norm(s: String): String =
        marcas.replace(Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD), "")

    fun lista(s: String): List<String> = s.lines().map { norm(it).trim() }.filter { it.isNotEmpty() }
}

/** Registo dos últimos eventos (aparece no ecrã). */
object Reg {
    private val lock = Any()

    fun log(ctx: Context, texto: String) {
        synchronized(lock) {
            val hora = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date())
            val novo = JSONArray()
            novo.put(JSONObject().put("h", hora).put("m", texto))
            val antigo = try {
                JSONArray(Prefs.get(ctx, "log", "[]"))
            } catch (e: Exception) {
                JSONArray()
            }
            for (i in 0 until minOf(antigo.length(), 59)) novo.put(antigo.get(i))
            Prefs.set(ctx, "log", novo.toString())
        }
    }
}

/** Notificações de aviso (por exemplo "pedido incerto"). */
object Avisos {
    fun mostrar(ctx: Context, titulo: String, texto: String) {
        try {
            if (Build.VERSION.SDK_INT >= 33 &&
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            Compat.canal(nm, "avisos", "Avisos", true)
            val n = Compat.builder(ctx, "avisos", true)
                .setContentTitle(titulo)
                .setContentText(texto)
                .setStyle(Notification.BigTextStyle().bigText(texto))
                .setSmallIcon(R.drawable.ic_stat)
                .setAutoCancel(true)
                .build()
            nm.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), n)
        } catch (e: Exception) {
            // um aviso nunca pode estragar o envio
        }
    }
}

/** Histórico de pedidos (aparece no ecrã "Pedidos"). st: ok | falha | incerto | meio | teste. bot: pendente | entregue | recusado | nao | teste */
object Hist {
    private val lock = Any()

    private fun ler(ctx: Context): JSONArray = try {
        JSONArray(Prefs.get(ctx, "hist", "[]"))
    } catch (e: Exception) {
        JSONArray()
    }

    fun add(
        ctx: Context, id: String, numero: String, mb: String, sim: String,
        cliente: String, st: String, det: String, bot: String
    ) {
        synchronized(lock) {
            val hora = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date())
            val novo = JSONArray()
            novo.put(
                JSONObject().put("h", hora).put("id", id).put("num", numero).put("mb", mb)
                    .put("sim", sim).put("cli", cliente).put("st", st)
                    .put("det", det.replace("\n", " ").take(300)).put("bot", bot)
            )
            val antigo = ler(ctx)
            for (i in 0 until minOf(antigo.length(), 199)) novo.put(antigo.get(i))
            Prefs.set(ctx, "hist", novo.toString())
        }
    }

    /** Estado de uma execução anterior deste pedido em que os megas podem ter saído (ok, incerto, meio), ou "". */
    fun anterior(ctx: Context, id: String): String = synchronized(lock) {
        val a = ler(ctx)
        var r = ""
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.optString("id") == id) {
                val st = o.optString("st")
                if (st == "ok" || st == "incerto" || st == "meio") { r = st; break }
            }
        }
        r
    }

    /** Regista se o bot recebeu (ou recusou) o aviso deste pedido. */
    fun botEstado(ctx: Context, id: String, estado: String) {
        synchronized(lock) {
            val a = ler(ctx)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (o.optString("id") == id && o.optString("bot") == "pendente") {
                    o.put("bot", estado)
                    break
                }
            }
            Prefs.set(ctx, "hist", a.toString())
        }
    }
}

/** PIN que tranca as definições (a execução do USSD não pode ser alterada sem ele). */
object Pin {
    @Volatile
    var aberto: Boolean = false

    private fun hash(pin: String): String =
        MessageDigest.getInstance("SHA-256").digest(("autosistema:$pin").toByteArray())
            .joinToString("") { "%02x".format(it) }

    fun existe(c: Context): Boolean = Prefs.get(c, "pinHash").isNotEmpty()

    fun definir(c: Context, pin: String): Boolean {
        if (pin.length < 4) return false
        if (existe(c) && !aberto) return false
        Prefs.set(c, "pinHash", hash(pin))
        aberto = true
        return true
    }

    fun abrir(c: Context, pin: String): Boolean {
        val ok = existe(c) && hash(pin) == Prefs.get(c, "pinHash")
        if (!ok) Thread.sleep(1000)
        aberto = ok
        return ok
    }
}
