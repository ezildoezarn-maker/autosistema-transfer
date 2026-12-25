package com.kreysam.autosistematransfer.monitor

import android.content.Context
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock

/**
 * Filtro + fila persistente + envio HTTP ao servidor do bot.
 * Se o servidor estiver em baixo, o SMS fica na fila e é reenviado (por ordem) a cada 10 s.
 */
object Sender {

    const val DEF_CORPO = "{\"sms\":\"{sms}\",\"remetente\":\"{remetente}\",\"hora\":\"{hora}\"}"
    const val DEF_REMETENTES = "M-Pesa\nMPESA\neMola"
    const val DEF_PALAVRAS = "Recebeste\nRecebeu"

    private val filaLock = Any()
    private val envioLock = ReentrantLock()

    // ---------- registo ----------
    fun log(ctx: Context, texto: String) {
        synchronized(filaLock) {
            val hora = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date())
            val novo = JSONArray()
            novo.put(JSONObject().put("h", hora).put("m", texto))
            val antigo = JSONArray(Prefs.get(ctx, "log", "[]"))
            for (i in 0 until minOf(antigo.length(), 29)) novo.put(antigo.get(i))
            Prefs.set(ctx, "log", novo.toString())
        }
    }

    // ---------- filtro ----------
    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    fun aceita(ctx: Context, remetente: String, corpo: String): Boolean {
        val rems = Prefs.get(ctx, "remetentes", DEF_REMETENTES).lines().map { norm(it) }.filter { it.isNotEmpty() }
        if (rems.isEmpty() && eCliente(remetente)) return false   // telemóvel de cliente nunca é pagamento
        if (rems.isNotEmpty()) {
            val r = norm(remetente)
            if (rems.none { r.contains(it) }) return false
        }
        val kws = Prefs.get(ctx, "palavras", DEF_PALAVRAS).lines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (kws.isNotEmpty()) {
            val c = corpo.lowercase()
            if (kws.none { c.contains(it) }) return false
        }
        return true
    }

    // ---------- fila ----------
    /** Remetente é um telemóvel de cliente (números de Moçambique 82-87), não uma operadora nem um código curto? */
    fun eCliente(remetente: String): Boolean {
        val r = remetente.trim()
        if (r.isEmpty() || r.any { it.isLetter() }) return false
        val d = r.filter { it.isDigit() }
        if (d.length < 9) return false
        return Regex("^8[2-7]\\d{7}$").matches(d.takeLast(9))
    }

    private val rajadas = HashMap<String, ArrayList<Long>>()

    /** Máx. 6 SMS por remetente em 10 min: se um número (ou outro bot) não pára de escrever, o excesso é ignorado. */
    fun limiteCliente(remetente: String): Boolean = synchronized(rajadas) {
        val agora = System.currentTimeMillis()
        val l = rajadas.getOrPut(remetente) { ArrayList() }
        l.removeAll { agora - it > 10 * 60_000L }
        if (l.size >= 6) return true
        l.add(agora)
        false
    }

    /** k = "" para pagamentos, "cli" para SMS de clientes (vão para o /entrada do bot). */
    fun enfileirar(ctx: Context, remetente: String, sms: String, ts: Long, k: String = "") {
        synchronized(filaLock) {
            val arr = JSONArray(Prefs.get(ctx, "fila", "[]"))
            arr.put(
                JSONObject().put("id", UUID.randomUUID().toString())
                    .put("r", remetente).put("s", sms).put("t", ts).put("n", 0).put("k", k)
            )
            Prefs.set(ctx, "fila", arr.toString())
            Hist.novo(ctx, arr.getJSONObject(arr.length() - 1).getString("id"), if (k == "cli") "💬 Cliente $remetente" else remetente, sms, ts)
        }
    }

    /** Está ainda na fila de envio? */
    fun naFila(ctx: Context, id: String): Boolean = synchronized(filaLock) {
        val arr = JSONArray(Prefs.get(ctx, "fila", "[]"))
        var r = false
        for (i in 0 until arr.length()) if (arr.getJSONObject(i).getString("id") == id) r = true
        r
    }

    fun pendentes(ctx: Context): Int = synchronized(filaLock) {
        JSONArray(Prefs.get(ctx, "fila", "[]")).length()
    }

    private fun primeiro(ctx: Context): JSONObject? = synchronized(filaLock) {
        val arr = JSONArray(Prefs.get(ctx, "fila", "[]"))
        if (arr.length() == 0) null else arr.getJSONObject(0)
    }

    private fun remover(ctx: Context, id: String) {
        synchronized(filaLock) {
            val arr = JSONArray(Prefs.get(ctx, "fila", "[]"))
            val novo = JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.getString("id") != id) novo.put(o)
            }
            Prefs.set(ctx, "fila", novo.toString())
        }
    }

    private fun marcarTentativa(ctx: Context, id: String): Int = synchronized(filaLock) {
        val arr = JSONArray(Prefs.get(ctx, "fila", "[]"))
        var n = 0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.getString("id") == id) {
                n = o.optInt("n", 0) + 1
                o.put("n", n)
            }
        }
        Prefs.set(ctx, "fila", arr.toString())
        n
    }

    fun processarFila(ctx: Context) {
        if (!com.kreysam.autosistematransfer.Licenca.ativa(ctx)) return  // fica na fila até renovar
        if (!envioLock.tryLock()) return
        try {
            while (true) {
                val item = primeiro(ctx) ?: return
                val id = item.getString("id")
                val r = item.getString("r")
                val s = item.getString("s")
                val t = item.getLong("t")
                val cli = item.optString("k") == "cli"
                val (codigo, resp) = if (cli) enviarCliente(ctx, r, s, id) else enviar(ctx, r, s, t)
                when {
                    codigo in 200..299 -> {
                        remover(ctx, id)
                        val recusado = Hist.recusou(resp)
                        Hist.estado(ctx, id, if (recusado) "recusado" else "enviado", resp)
                        val msg = (if (recusado) "🟠 $r → recusado pelo servidor ($resp)" else "✅ $r → HTTP $codigo")
                        log(ctx, msg)
                        Prefs.set(ctx, "ultimoEnvio", msg)
                    }
                    codigo in 400..499 && codigo != 408 && codigo != 429 -> {
                        remover(ctx, id)
                        Hist.estado(ctx, id, "recusado", "HTTP $codigo $resp")
                        val msg = "❌ $r → HTTP $codigo $resp (descartado)"
                        log(ctx, msg)
                        Prefs.set(ctx, "ultimoEnvio", msg)
                    }
                    else -> {
                        val n = marcarTentativa(ctx, id)
                        if (cli && n >= 3) {
                            remover(ctx, id)
                            Hist.estado(ctx, id, "falhado", "$codigo $resp", n)
                            log(ctx, "❌ $r → desistiu após 3 tentativas ($codigo $resp)")
                            continue
                        }
                        Hist.estado(ctx, id, if (n >= 3) "falhado" else "pendente", "$codigo $resp", n)
                        val msg = "⚠️ $r → falhou ($codigo $resp), a tentar de novo"
                        if (n == 1) log(ctx, msg)
                        Prefs.set(ctx, "ultimoEnvio", msg)
                        return
                    }
                }
            }
        } finally {
            envioLock.unlock()
        }
    }

    // ---------- SMS de clientes -> /entrada do bot ----------
    fun enviarCliente(ctx: Context, de: String, texto: String, idMsg: String = ""): Pair<Int, String> {
        val b = SmsSaida.base(ctx)
        if (b.isEmpty()) return -1 to "endereço do bot vazio (cartão Enviar SMS aos clientes)"
        return try {
            val c = URL("$b/entrada").openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 20000
            c.requestMethod = "POST"
            val tk = Prefs.get(ctx, "smsToken").trim()
            if (tk.isNotEmpty()) c.setRequestProperty("x-token", tk)
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val corpo = JSONObject().put("from", de).put("text", texto).put("id", idMsg).toString()
            c.outputStream.use { it.write(corpo.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val txt = (stream?.bufferedReader()?.use { it.readText() } ?: "").take(200)
            c.disconnect()
            code to txt
        } catch (e: java.net.SocketTimeoutException) {
            // o bot recebeu mas demorou a responder: NÃO repetir (era assim que o cliente recebia respostas sem parar)
            if ((e.message ?: "").contains("connect", true)) -1 to "sem ligação ao bot" else 200 to "sem resposta a tempo (assumido entregue)"
        } catch (e: Exception) {
            -1 to (e.message ?: e.javaClass.simpleName)
        }
    }

    // ---------- HTTP ----------
    fun enviar(ctx: Context, remetente: String, sms: String, ts: Long): Pair<Int, String> {
        val urlTpl = Prefs.get(ctx, "url").trim()
        if (urlTpl.isEmpty()) return -1 to "URL do servidor vazia"
        val metodo = Prefs.get(ctx, "metodo", "POST").uppercase()
        val corpoTpl = Prefs.get(ctx, "corpo", DEF_CORPO)
        val hora = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ts))
        val device = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        val ph = Regex("\\{(sms|remetente|hora|timestamp|device)\\}")

        fun subst(tpl: String, esc: (String) -> String): String = ph.replace(tpl) { m ->
            when (m.groupValues[1]) {
                "sms" -> esc(sms)
                "remetente" -> esc(remetente)
                "hora" -> esc(hora)
                "timestamp" -> ts.toString()
                else -> esc(device)
            }
        }

        return try {
            val url = subst(urlTpl) { URLEncoder.encode(it, "UTF-8") }
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.requestMethod = if (metodo == "GET") "GET" else "POST"

            val token = Prefs.get(ctx, "token").trim()
            if (token.isNotEmpty()) {
                val h = Prefs.get(ctx, "tokenHeader", "Authorization").trim().ifEmpty { "Authorization" }
                c.setRequestProperty(h, if (h.equals("Authorization", true)) "Bearer $token" else token)
            }

            if (metodo != "GET") {
                val t = corpoTpl.trim()
                val json = t.startsWith("{") || t.startsWith("[")
                val corpo = if (json) {
                    subst(corpoTpl) { v -> JSONObject.quote(v).let { q -> q.substring(1, q.length - 1) } }
                } else {
                    subst(corpoTpl) { v -> URLEncoder.encode(v, "UTF-8") }
                }
                c.doOutput = true
                c.setRequestProperty(
                    "Content-Type",
                    if (json) "application/json; charset=utf-8" else "application/x-www-form-urlencoded; charset=utf-8"
                )
                c.outputStream.use { it.write(corpo.toByteArray(Charsets.UTF_8)) }
            }

            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val txt = (stream?.bufferedReader()?.use { it.readText() } ?: "").take(200)
            c.disconnect()
            code to txt
        } catch (e: Exception) {
            -1 to (e.message ?: e.javaClass.simpleName)
        }
    }
}
