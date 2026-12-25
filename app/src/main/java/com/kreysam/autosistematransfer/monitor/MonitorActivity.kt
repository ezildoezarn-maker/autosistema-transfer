package com.kreysam.autosistematransfer.monitor

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

class MonitorActivity : Activity() {

    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "Android")
        setContentView(web)
        web.loadUrl("file:///android_asset/monitor.html")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        if (!com.kreysam.autosistematransfer.Licenca.ativa(this)) {
            startActivity(Intent(this, com.kreysam.autosistematransfer.AtivarActivity::class.java))
        }
    }

    private fun temPerm(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun temSms() = temPerm(Manifest.permission.RECEIVE_SMS)

    inner class Bridge {

        @JavascriptInterface
        fun getStatus(): String {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            return JSONObject()
                .put("sms", temSms())
                .put("envioSms", temPerm(Manifest.permission.SEND_SMS))
                .put("telefone", temPerm(Manifest.permission.READ_PHONE_STATE))
                .put("bateria", pm.isIgnoringBatteryOptimizations(packageName))
                .put("ativo", Prefs.get(this@MonitorActivity, "ativo", "0") == "1")
                .put("pendentes", Sender.pendentes(this@MonitorActivity))
                .put("ultimoEnvio", Prefs.get(this@MonitorActivity, "ultimoEnvio"))
                .put("ultimoTeste", Prefs.get(this@MonitorActivity, "ultimoTeste"))
                .toString()
        }

        @JavascriptInterface
        fun getLog(): String = Prefs.get(this@MonitorActivity, "log", "[]")

        @JavascriptInterface
        fun getConfig(): String = JSONObject()
            .put("url", Prefs.get(this@MonitorActivity, "url"))
            .put("metodo", Prefs.get(this@MonitorActivity, "metodo", "POST"))
            .put("corpo", Prefs.get(this@MonitorActivity, "corpo", Sender.DEF_CORPO))
            .put("token", Prefs.get(this@MonitorActivity, "token"))
            .put("tokenHeader", Prefs.get(this@MonitorActivity, "tokenHeader", "Authorization"))
            .put("remetentes", Prefs.get(this@MonitorActivity, "remetentes", Sender.DEF_REMETENTES))
            .put("palavras", Prefs.get(this@MonitorActivity, "palavras", Sender.DEF_PALAVRAS))
            .toString()

        @JavascriptInterface
        fun salvarConfig(
            url: String, metodo: String, corpo: String, token: String,
            tokenHeader: String, remetentes: String, palavras: String
        ) {
            val c = this@MonitorActivity
            Prefs.set(c, "url", url.trim())
            Prefs.set(c, "metodo", metodo)
            Prefs.set(c, "corpo", corpo)
            Prefs.set(c, "token", token.trim())
            Prefs.set(c, "tokenHeader", tokenHeader.trim())
            Prefs.set(c, "remetentes", remetentes)
            Prefs.set(c, "palavras", palavras)
        }

        // Encaminhar pagamentos por SMS: número de destino + SIM ("0" padrão, "1", "2")
        @JavascriptInterface
        fun getEncaminhar(): String {
            val c = this@MonitorActivity
            val sims = JSONArray()
            EncaminharSms.nomesSims(c).forEach { sims.put(it) }
            return JSONObject()
                .put("numero", Prefs.get(c, "fwdNumero"))
                .put("sim", Prefs.get(c, "fwdSim", "0"))
                .put("sims", sims)
                .toString()
        }

        @JavascriptInterface
        fun salvarEncaminhar(numero: String, sim: String) {
            val c = this@MonitorActivity
            Prefs.set(c, "fwdNumero", numero.filter { it.isDigit() || it == '+' })
            Prefs.set(c, "fwdSim", if (sim == "1" || sim == "2") sim else "0")
        }

        // Enviar SMS aos clientes a pedido do bot (substitui o webhook do MacroDroid)
        @JavascriptInterface
        fun getSms(): String {
            val c = this@MonitorActivity
            return JSONObject()
                .put("ativo", Prefs.get(c, "smsAtivo", "0"))
                .put("base", Prefs.get(c, "smsBase"))
                .put("token", Prefs.get(c, "smsToken"))
                .put("sim", Prefs.get(c, "smsSim", "0"))
                .put("ultimo", Prefs.get(c, "ultimoSms"))
                .put("cli", Prefs.get(c, "cliAtivo", "0"))
                .put("pag", Prefs.get(c, "pagAtivo", "1"))
                .toString()
        }

        @JavascriptInterface
        fun salvarSms(ativo: String, base: String, token: String, sim: String, cli: String, pag: String) {
            val c = this@MonitorActivity
            Prefs.set(c, "smsAtivo", if (ativo == "1") "1" else "0")
            Prefs.set(c, "smsBase", base.trim())
            Prefs.set(c, "smsToken", token.trim())
            Prefs.set(c, "smsSim", if (sim == "1" || sim == "2") sim else "0")
            Prefs.set(c, "cliAtivo", if (cli == "1") "1" else "0")
            Prefs.set(c, "pagAtivo", if (pag == "0") "0" else "1")
        }

        @JavascriptInterface
        fun pedirPermissoes() {
            runOnUiThread {
                val lista = mutableListOf(
                    Manifest.permission.RECEIVE_SMS,
                    Manifest.permission.SEND_SMS,
                    Manifest.permission.READ_PHONE_STATE
                )
                if (Build.VERSION.SDK_INT >= 33) lista.add(Manifest.permission.POST_NOTIFICATIONS)
                ActivityCompat.requestPermissions(this@MonitorActivity, lista.toTypedArray(), 1)
            }
        }

        @JavascriptInterface
        fun abrirInfoApp() {
            runOnUiThread {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                )
            }
        }

        @JavascriptInterface
        fun pedirIgnorarBateria() {
            runOnUiThread {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                )
            }
        }

        @JavascriptInterface
        fun iniciar() {
            Prefs.set(this@MonitorActivity, "ativo", "1")
            runOnUiThread {
                ContextCompat.startForegroundService(this@MonitorActivity, Intent(this@MonitorActivity, MonitorService::class.java))
            }
        }

        @JavascriptInterface
        fun parar() {
            Prefs.set(this@MonitorActivity, "ativo", "0")
            runOnUiThread { stopService(Intent(this@MonitorActivity, MonitorService::class.java)) }
        }

        @JavascriptInterface
        fun limparFila() {
            Prefs.set(this@MonitorActivity, "fila", "[]")
            Hist.fecharPendentes(this@MonitorActivity)
        }

        @JavascriptInterface
        fun getHist(): String = Hist.json(this@MonitorActivity)

        @JavascriptInterface
        fun limparHist() {
            Hist.limpar(this@MonitorActivity)
        }

        /** Põe outra vez na fila um pagamento recusado ou falhado. Devolve "ok" ou o motivo. */
        @JavascriptInterface
        fun reenviar(id: String): String {
            val c = this@MonitorActivity
            val o = Hist.obter(c, id) ?: return "Não encontrei este pagamento."
            if (Sender.naFila(c, id)) return "Ainda está na fila a ser enviado."
            val st = o.optString("st")
            if (st != "recusado" && st != "falhado") return "Só dá para reenviar recusados ou falhados."
            Sender.enfileirar(c, o.optString("r"), o.optString("s"), o.optLong("t"))
            Hist.marcarReenviado(c, id)
            val app = c.applicationContext
            Thread { try { Sender.processarFila(app) } catch (e: Exception) { } }.start()
            return "ok"
        }

        @JavascriptInterface
        fun testarEnvio(remetente: String, sms: String) {
            val app = this@MonitorActivity.applicationContext
            Prefs.set(app, "ultimoTeste", "⏳ A enviar…")
            Thread {
                val (codigo, resp) = Sender.enviar(app, remetente, sms, System.currentTimeMillis())
                val ok = codigo in 200..299
                val msg = "${if (ok) "✅" else "❌"} HTTP $codigo · $resp"
                Prefs.set(app, "ultimoTeste", msg)
                Sender.log(app, "Teste: $msg")
            }.start()
        }
    }
}
