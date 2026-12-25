package com.kreysam.autosistematransfer

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {

    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Migra.correr(applicationContext)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webChromeClient = Caixas()
        web.addJavascriptInterface(Bridge(), "Android")
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
        aplicarTela()
    }

    override fun onResume() {
        super.onResume()
        if (!Licenca.ativa(this)) startActivity(Intent(this, AtivarActivity::class.java))
        aplicarTela()
        garantirServico()
    }

    /** "Manter o ecrã ligado": enquanto a app está à frente, o ecrã não apaga. */
    private fun aplicarTela() {
        if (Prefs.get(this, "telaAcesa", "0") == "1") {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun estaFixada(): Boolean = try {
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        am.lockTaskModeState != android.app.ActivityManager.LOCK_TASK_MODE_NONE
    } catch (e: Exception) {
        false
    }

    /** Sem isto o Android ignora confirm()/alert()/prompt() da página (e o botão Parar nunca funcionava). */
    private inner class Caixas : android.webkit.WebChromeClient() {
        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult): Boolean {
            android.app.AlertDialog.Builder(this@MainActivity)
                .setMessage(message)
                .setPositiveButton("OK") { _, _ -> result.confirm() }
                .setOnCancelListener { result.cancel() }
                .show()
            return true
        }

        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult): Boolean {
            android.app.AlertDialog.Builder(this@MainActivity)
                .setMessage(message)
                .setPositiveButton("OK") { _, _ -> result.confirm() }
                .setNegativeButton("Cancelar") { _, _ -> result.cancel() }
                .setOnCancelListener { result.cancel() }
                .show()
            return true
        }

        override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: android.webkit.JsPromptResult): Boolean {
            val campo = android.widget.EditText(this@MainActivity)
            campo.setText(defaultValue ?: "")
            // texto muito grande não pode empurrar os botões OK/Cancelar para fora do ecrã
            campo.maxLines = 6
            campo.isVerticalScrollBarEnabled = true
            campo.movementMethod = android.text.method.ScrollingMovementMethod()
            android.app.AlertDialog.Builder(this@MainActivity)
                .setMessage(message)
                .setView(campo)
                .setPositiveButton("OK") { _, _ -> result.confirm(campo.text.toString()) }
                .setNegativeButton("Cancelar") { _, _ -> result.cancel() }
                .setOnCancelListener { result.cancel() }
                .show()
            return true
        }
    }

    /** Se o dono deixou o app "Ligado" mas o serviço morreu (ex.: ao mexer na acessibilidade), arranca-o outra vez. */
    private fun garantirServico() {
        try {
            if (Prefs.get(this, "ativo", "0") == "1" && !TransferService.vivo) {
                Compat.iniciarServico(this, Intent(this, TransferService::class.java))
            }
        } catch (e: Exception) {
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    private val chaves = listOf(
        "servidor", "token", "telefone", "intervalo", "codigo", "codigoMB", "codigoDireto",
        "passosSim1", "passosSim2", "palavrasOk", "palavrasErro", "timeout",
        "lerSaldoApos", "labelSaldo", "exigirSaldo", "tentativas", "saldoBaixo", "voz", "ussdNum1", "ussdNum2", "passosNum1", "passosNum2", "cobrirUssd", "ussdSaldo1", "ussdSaldo2", "passosSaldo1", "passosSaldo2",
        "passosSemanal", "passosMensal", "tabelaSemanal", "tabelaMensal", "palavrasOkPlano", "palavrasBug", "codigoEnvSaldo", "passosEnvSaldo", "palavrasOkEnvSaldo", "palavrasLimite"
    )

    override fun onStop() {
        Pin.aberto = false   // ao sair da app, as definições voltam a ficar trancadas
        super.onStop()
    }

    inner class Bridge {

        @JavascriptInterface
        fun abrirMonitor() {
            runOnUiThread {
                startActivity(Intent(this@MainActivity, com.kreysam.autosistematransfer.monitor.MonitorActivity::class.java))
            }
        }

        @JavascriptInterface
        fun getStatus(): String {
            val c = this@MainActivity
            garantirServico()
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            val agora = System.currentTimeMillis()
            val sims = JSONArray()
            Ussd.nomes(c).forEach { sims.put(it) }
            return JSONObject()
                .put("call", Ussd.temCall(c))
                .put("estado", Ussd.temEstado(c))
                .put("acess", UssdAccessibilityService.instance != null)
                .put("bateria", pm.isIgnoringBatteryOptimizations(packageName))
                .put("ativo", Prefs.get(c, "ativo", "0") == "1")
                .put("online", Estado.online > 0 && agora - Estado.online < 20000)
                .put("erroRede", Estado.ultimoErroRede)
                .put("emCurso", Estado.emCurso)
                .put("saida", Bot.pendentes(c))
                .put("sims", sims)
                .put("pacote", Estado.ultimoPacote)
                .put("espelho", Prefs.get(c, "espelho"))
                .put("ultimoResultado", Prefs.get(c, "ultimoResultado"))
                .put("ultimoTeste", Prefs.get(c, "ultimoTeste"))
                .put("problema", Prontidao.problema(c) ?: "")
                .put("temPin", Pin.existe(c))
                .put("aberto", Pin.aberto)
                .put("telefone", Bot.telefone(c))
                .put("servidorOk", Bot.base(c).isNotEmpty())
                .put("saldos", Saldo.ler(c))
                .put("numeros", Numeros.todos(c))
                .put("fornEstado", Prefs.get(c, "fornEstado"))
                .put("fornAtivo", Forn.ativo)
                .put("religar", Acess.podeReligar(c))
                .put("temPinTel", Prefs.get(c, "pinTelefone").isNotEmpty())
                .put("dadosLivres", Rede.dadosLivres(c))
                .put("telaAcesa", Prefs.get(c, "telaAcesa", "0") == "1")
                .put("fixada", estaFixada())
                .toString()
        }

        @JavascriptInterface
        fun getLog(): String = Prefs.get(this@MainActivity, "log", "[]")

        @JavascriptInterface
        fun getHist(): String = Prefs.get(this@MainActivity, "hist", "[]")

        @JavascriptInterface
        fun telaAcesa(on: Boolean) {
            Prefs.set(this@MainActivity, "telaAcesa", if (on) "1" else "0")
            runOnUiThread { aplicarTela() }
        }

        /** Fixa a app no ecrã (o Android pede confirmação na primeira vez). */
        @JavascriptInterface
        fun pedirCapa() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
                } catch (e: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun fixarTela() {
            runOnUiThread {
                try {
                    startLockTask()
                } catch (e: Exception) {
                    Reg.log(this@MainActivity, "Não consegui fixar o ecrã: ${e.message}")
                }
            }
        }

        /** Desafixa. Se houver PIN, tem de estar certo. */
        @JavascriptInterface
        fun desfixarTela(pin: String): Boolean {
            val c = this@MainActivity
            if (Pin.existe(c)) {
                val antes = Pin.aberto
                val ok = Pin.abrir(c, pin.trim())
                Pin.aberto = antes
                if (!ok) return false
            }
            runOnUiThread {
                try {
                    stopLockTask()
                } catch (e: Exception) {
                }
            }
            return true
        }

        /** PIN do bloqueio do telefone, só para o app desbloquear antes de enviar. Nunca é devolvido à interface nem entra no backup. */
        @JavascriptInterface
        fun guardarPinTelefone(pin: String): Boolean {
            if (!Pin.aberto) return false
            val p = pin.filter { it.isDigit() }
            if (p.isNotEmpty() && p.length < 4) return false
            Prefs.set(this@MainActivity, "pinTelefone", p)
            return true
        }

        @JavascriptInterface
        fun testarVoz() {
            Voz.falar(this@MainActivity.applicationContext, "1024 megabytes enviados com sucesso")
        }

        @JavascriptInterface
        fun consultarSaldos() {
            Comandos.executar(this@MainActivity.applicationContext, listOf("saldo"))
        }

        @JavascriptInterface
        fun consultarNumeros() {
            Numeros.consultarTodos(this@MainActivity.applicationContext)
        }

        /** Fornecimento: MB a vários números, sem passar pelo bot. Devolve "ok" ou o motivo. */
        @JavascriptInterface
        fun fornecer(sim: String, mb: String, numerosTexto: String): String {
            if (!Licenca.ativa(this@MainActivity)) return "Aluguer terminado."
            val c = this@MainActivity
            if (Pin.existe(c) && !Pin.aberto) return "Abra as Definições com o PIN primeiro (o fornecimento gasta megas)."
            if (Forn.ativo) return "Já há um fornecimento em curso."
            val q = mb.filter { it.isDigit() }
            if ((q.toLongOrNull() ?: 0L) <= 0L) return "Quantidade de MB inválida."
            val lista = Forn.numeros(numerosTexto)
            if (lista.isEmpty()) return "Não encontrei números válidos (9 dígitos a começar por 82 a 87)."
            if (lista.size > 50) return "Máximo de 50 números de cada vez."
            Forn.iniciar(c.applicationContext, if (sim == "2") "SIM2" else "SIM1", q, lista)
            return "ok"
        }

        @JavascriptInterface
        fun pararFornecimento() {
            Forn.cancelar = true
        }

        @JavascriptInterface
        fun definirPin(pin: String): Boolean = Pin.definir(this@MainActivity, pin.trim())

        @JavascriptInterface
        fun abrirPin(pin: String): Boolean = Pin.abrir(this@MainActivity, pin.trim())

        @JavascriptInterface
        fun trancar() {
            Pin.aberto = false
        }

        @JavascriptInterface
        fun getConfig(): String {
            val c = this@MainActivity
            if (!Pin.aberto) return "{}"
            return JSONObject()
                .put("servidor", Prefs.get(c, "servidor"))
                .put("token", Prefs.get(c, "token"))
                .put("telefone", Prefs.get(c, "telefone", Def.TELEFONE))
                .put("intervalo", Prefs.get(c, "intervalo", Def.INTERVALO))
                .put("codigo", Prefs.get(c, "codigo", Def.CODIGO))
                .put("codigoMB", Prefs.get(c, "codigoMB", Def.CODIGO_MB))
                .put("codigoDireto", Prefs.get(c, "codigoDireto"))
                .put("passosSim1", Prefs.get(c, "passosSim1", Def.PASSOS))
                .put("passosSim2", Prefs.get(c, "passosSim2", Def.PASSOS_SIM2))
                .put("palavrasOk", Prefs.get(c, "palavrasOk", Def.OK))
                .put("palavrasErro", Prefs.get(c, "palavrasErro", Def.ERRO))
                .put("timeout", Prefs.get(c, "timeout", Def.TIMEOUT))
                .put("lerSaldoApos", Prefs.get(c, "lerSaldoApos", Def.LER_APOS))
                .put("labelSaldo", Prefs.get(c, "labelSaldo"))
                .put("exigirSaldo", Prefs.get(c, "exigirSaldo", "0"))
                .put("tentativas", Prefs.get(c, "tentativas", Def.TENTATIVAS))
                .put("saldoBaixo", Prefs.get(c, "saldoBaixo", "500"))
                .put("voz", Prefs.get(c, "voz", "1"))
                .put("ussdNum1", Prefs.get(c, "ussdNum1"))
                .put("ussdNum2", Prefs.get(c, "ussdNum2"))
                .put("cobrirUssd", Prefs.get(c, "cobrirUssd", "0"))
                .put("ussdSaldo1", Prefs.get(c, "ussdSaldo1"))
                .put("ussdSaldo2", Prefs.get(c, "ussdSaldo2"))
                .put("passosSaldo1", Prefs.get(c, "passosSaldo1"))
                .put("passosSaldo2", Prefs.get(c, "passosSaldo2"))
                .put("cobrirPode", Capa.pode(c))
                .put("passosNum1", Prefs.get(c, "passosNum1"))
                .put("passosNum2", Prefs.get(c, "passosNum2"))
                .put("passosSemanal", Prefs.get(c, "passosSemanal", Def.PASSOS_SEMANAL))
                .put("passosMensal", Prefs.get(c, "passosMensal", Def.PASSOS_MENSAL))
                .put("tabelaSemanal", Prefs.get(c, "tabelaSemanal", Def.TABELA_SEMANAL))
                .put("tabelaMensal", Prefs.get(c, "tabelaMensal", Def.TABELA_MENSAL))
                .put("palavrasOkPlano", Prefs.get(c, "palavrasOkPlano"))
                .put("palavrasBug", Prefs.get(c, "palavrasBug", Def.BUG))
                .put("palavrasLimite", Prefs.get(c, "palavrasLimite", "").ifBlank { Def.LIMITE })
                .put("codigoEnvSaldo", Prefs.get(c, "codigoEnvSaldo", Def.CODIGO_ENVSALDO))
                .put("passosEnvSaldo", Prefs.get(c, "passosEnvSaldo", Def.PASSOS_ENVSALDO))
                .put("palavrasOkEnvSaldo", Prefs.get(c, "palavrasOkEnvSaldo", Def.OK_ENVSALDO))
                .toString()
        }

        @JavascriptInterface
        fun salvarConfig(json: String) {
            val c = this@MainActivity
            if (!Pin.aberto) return
            try {
                val o = JSONObject(json)
                for (k in chaves) {
                    if (o.has(k)) {
                        val v = o.optString(k, "")
                        Prefs.set(c, k, if (k == "servidor" || k == "token") v.trim() else v)
                    }
                }
            } catch (e: Exception) {
                Reg.log(c, "Configuração inválida: ${e.message}")
            }
        }

        /** Backup das definições (inclui token e PIN: não partilhar). Só com as definições abertas. */
        @JavascriptInterface
        fun exportarBackup(): String {
            val c = this@MainActivity
            if (!Pin.aberto) return ""
            val o = JSONObject().put("app", "autosistema-transfer").put("v", 1)
            for (k in chaves) o.put(k, Prefs.get(c, k))
            o.put("pinHash", Prefs.get(c, "pinHash"))
            return o.toString()
        }

        @JavascriptInterface
        fun copiarBackup(): Boolean {
            val txt = exportarBackup()
            if (txt.isEmpty()) return false
            runOnUiThread {
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("backup", txt))
            }
            return true
        }

        /** Restaura. Num telefone novo (sem PIN) é permitido; se já há PIN, as definições têm de estar abertas. */
        @JavascriptInterface
        fun restaurarBackup(json: String): String {
            val c = this@MainActivity
            if (Pin.existe(c) && !Pin.aberto) return "Abra as definições com o PIN primeiro."
            try {
                val o = JSONObject(json.trim())
                if (o.optString("app") != "autosistema-transfer") return "Isto não é um backup do Autosistema Transfer."
                for (k in chaves) {
                    if (o.has(k)) Prefs.set(c, k, o.optString(k, ""))
                }
                val ph = o.optString("pinHash", "")
                if (ph.length == 64) Prefs.set(c, "pinHash", ph)
                Pin.aberto = false
                Reg.log(c, "♻️ Definições restauradas do backup.")
                return "ok"
            } catch (e: Exception) {
                return "Backup inválido: ${e.message}"
            }
        }

        @JavascriptInterface
        fun pedirPermissoes() {
            runOnUiThread {
                val lista = mutableListOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)
                if (Build.VERSION.SDK_INT >= 33) lista.add(Manifest.permission.POST_NOTIFICATIONS)
                requestPermissions(lista.toTypedArray(), 1)
            }
        }

        @JavascriptInterface
        fun abrirAcessibilidade() {
            runOnUiThread { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }

        @JavascriptInterface
        fun abrirInfoApp() {
            runOnUiThread {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }

        /** Ecrã do Android onde se permite ao app usar dados com o ecrã desligado / com a poupança de dados ligada. */
        @JavascriptInterface
        fun abrirDadosSegundoPlano() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, Uri.parse("package:$packageName")))
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            }
        }

        @JavascriptInterface
        fun pedirIgnorarBateria() {
            runOnUiThread {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }
        }

        @JavascriptInterface
        fun iniciar() {
            Prefs.set(this@MainActivity, "ativo", "1")
            runOnUiThread {
                Compat.iniciarServico(this@MainActivity, Intent(this@MainActivity, TransferService::class.java))
            }
        }

        @JavascriptInterface
        fun parar() {
            Prefs.set(this@MainActivity, "ativo", "0")
            val app = this@MainActivity.applicationContext
            Thread { try { Bot.avisarParado(app) } catch (e: Exception) { } }.start()   // o bot não deve achar que é avaria
            runOnUiThread { stopService(Intent(this@MainActivity, TransferService::class.java)) }
        }

        @JavascriptInterface
        fun limparSaida() {
            Bot.limparSaida(this@MainActivity)
        }

        /** Teste manual: corre o fluxo todo mas NUNCA avisa o bot. Com "ensaio" não envia o último passo. */
        @JavascriptInterface
        fun testar(numero: String, mb: String, sim: String, ensaio: Boolean) {
            if (!Licenca.ativa(this@MainActivity)) return
            val app = this@MainActivity.applicationContext
            val p = Pedido(
                "TESTE",
                numero.filter { it.isDigit() }.takeLast(9),
                mb.filter { it.isDigit() },
                if (sim == "2") "SIM2" else "SIM1",
                "teste"
            )
            val invalido = Engine.validar(p)
            if (invalido != null) {
                Prefs.set(app, "ultimoTeste", "❌ $invalido")
                Hist.add(app, "TESTE", p.numero, p.mb, p.sim, "teste", "teste", "Teste inválido: $invalido", "teste")
                return
            }
            if (!Engine.sem.tryAcquire()) {
                Prefs.set(app, "ultimoTeste", "⏳ Já há um envio em curso, espere acabar")
                return
            }
            Prefs.set(app, "ultimoTeste", "⏳ A executar…")
            Thread {
                try {
                    Estado.emCurso = "TESTE · ${p.mb}MB → ${p.numero} (${p.sim})"
                    Reg.log(app, "🧪 Teste: ${p.mb}MB → ${p.numero} (${p.sim})${if (ensaio) " [ensaio]" else ""}")
                    val r = Engine.executar(app, p, ensaio)
                    val marca = when (r.tipo) {
                        Tipo.OK -> "✅ Sucesso"
                        Tipo.FALHA -> "❌ Falhou"
                        Tipo.INCERTO -> "❓ Incerto"
                        Tipo.ENSAIO -> "🧪 Ensaio"
                        Tipo.AVISO -> "⚠️ Aviso (o pedido real ficaria em espera)"
                    }
                    val msg = "$marca: ${r.texto.replace("\n", " ").take(260)}"
                    Prefs.set(app, "ultimoTeste", msg)
                    Hist.add(app, "TESTE", p.numero, p.mb, p.sim, "teste", "teste", msg, "teste")
                    Reg.log(app, msg)
                } catch (e: Exception) {
                    Prefs.set(app, "ultimoTeste", "❌ Erro no teste: ${e.message}")
                } finally {
                    Estado.emCurso = ""
                    Engine.sem.release()
                }
            }.start()
        }
    }
}
