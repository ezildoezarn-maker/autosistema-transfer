package com.kreysam.autosistematransfer.monitor

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * SMS que o bot quer enviar aos clientes (avisos de expiração, respostas...). Substitui o webhook do MacroDroid:
 * o app pergunta ao bot GET /sms/proximo, envia pelo SIM escolhido e responde POST /sms/resultado.
 */
object SmsSaida {

    fun base(ctx: Context): String {
        val bruto = Prefs.get(ctx, "smsBase").trim()
        if (bruto.isEmpty()) return ""
        return try {
            val u = URL(if (bruto.contains("://")) bruto else "http://$bruto")
            val porta = if (u.port > 0) ":${u.port}" else ""
            "${u.protocol}://${u.host}$porta"
        } catch (e: Exception) {
            bruto.trimEnd('/')
        }
    }

    private fun http(ctx: Context, metodo: String, caminho: String, json: String?): Pair<Int, String> {
        val b = base(ctx)
        if (b.isEmpty()) return -1 to "endereço do bot vazio"
        return try {
            val c = URL(b + caminho).openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.requestMethod = metodo
            val tk = Prefs.get(ctx, "smsToken").trim()
            if (tk.isNotEmpty()) c.setRequestProperty("x-token", tk)
            if (json != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val txt = (stream?.bufferedReader()?.use { it.readText() } ?: "").take(2000)
            c.disconnect()
            code to txt
        } catch (e: Exception) {
            -1 to (e.message ?: e.javaClass.simpleName)
        }
    }

    @Volatile private var ultimoErro = ""

    /** Uma volta: pede um SMS ao bot e envia-o. Devolve true se havia algum (para perguntar logo a seguir). */
    fun processar(ctx: Context): Boolean {
        if (!com.kreysam.autosistematransfer.Licenca.ativa(ctx)) return false
        if (Prefs.get(ctx, "smsAtivo", "0") != "1") return false
        val (code, corpo) = http(ctx, "GET", "/sms/proximo", null)
        if (code !in 200..299) {
            val msg = "$code ${corpo.take(80)}"
            if (msg != ultimoErro) Sender.log(ctx, "⚠️ SMS: o bot não respondeu ($msg)")
            ultimoErro = msg
            return false
        }
        ultimoErro = ""
        val job = try { JSONObject(corpo).optJSONObject("job") } catch (e: Exception) { null } ?: return false
        val id = job.optString("id")
        val numero = job.optString("numero").filter { it.isDigit() || it == '+' }
        val texto = job.optString("texto")
        if (id.isEmpty() || numero.isEmpty() || texto.isEmpty()) {
            http(ctx, "POST", "/sms/resultado", JSONObject().put("id", id).put("ok", false).put("motivo", "SMS inválido").toString())
            return true
        }
        // o mesmo SMS (mesmo id) nunca é enviado duas vezes
        val vistos = try { org.json.JSONArray(Prefs.get(ctx, "smsIds", "[]")) } catch (e: Exception) { org.json.JSONArray() }
        for (i in 0 until vistos.length()) if (vistos.optString(i) == id) {
            Sender.log(ctx, "🔁 SMS repetido ($id) → não enviado outra vez")
            http(ctx, "POST", "/sms/resultado", JSONObject().put("id", id).put("ok", true).put("motivo", "duplicado").toString())
            return true
        }
        val novos = org.json.JSONArray().put(id)
        for (i in 0 until minOf(vistos.length(), 49)) novos.put(vistos.get(i))
        Prefs.set(ctx, "smsIds", novos.toString())
        val erro = EncaminharSms.enviar(ctx, numero, texto, Prefs.get(ctx, "smsSim", "0"))
        if (erro == null) {
            Sender.log(ctx, "📤 SMS para $numero: ${texto.replace("\n", " ").take(60)}")
            Prefs.set(ctx, "ultimoSms", "✅ $numero")
        } else {
            Sender.log(ctx, "❌ SMS para $numero falhou: $erro")
            Prefs.set(ctx, "ultimoSms", "❌ $numero: $erro")
        }
        http(ctx, "POST", "/sms/resultado", JSONObject().put("id", id).put("ok", erro == null).put("motivo", erro ?: "").toString())
        Thread.sleep(1500)   // um SMS de cada vez, sem pressa: a operadora não gosta de rajadas
        return true
    }
}
