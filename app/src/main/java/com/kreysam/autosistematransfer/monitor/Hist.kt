package com.kreysam.autosistematransfer.monitor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Histórico dos pagamentos: pendente, enviado, recusado (o servidor respondeu "não") ou falhado (não chegou ao servidor).
 * Guarda os últimos 200.
 */
object Hist {
    private val lock = Any()
    private const val MAX = 200

    private fun ler(ctx: Context): JSONArray = try {
        JSONArray(Prefs.get(ctx, "hist", "[]"))
    } catch (e: Exception) {
        JSONArray()
    }

    fun novo(ctx: Context, id: String, remetente: String, sms: String, ts: Long) {
        synchronized(lock) {
            val novo = JSONArray()
            novo.put(
                JSONObject().put("id", id).put("t", ts).put("r", remetente).put("s", sms.take(400))
                    .put("st", "pendente").put("resp", "").put("n", 0)
            )
            val a = ler(ctx)
            for (i in 0 until minOf(a.length(), MAX - 1)) novo.put(a.get(i))
            Prefs.set(ctx, "hist", novo.toString())
        }
    }

    fun estado(ctx: Context, id: String, st: String, resp: String, n: Int = -1) {
        synchronized(lock) {
            val a = ler(ctx)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (o.optString("id") == id) {
                    o.put("st", st).put("resp", resp.replace("\n", " ").take(200))
                    if (n >= 0) o.put("n", n)
                    break
                }
            }
            Prefs.set(ctx, "hist", a.toString())
        }
    }

    fun obter(ctx: Context, id: String): JSONObject? = synchronized(lock) {
        val a = ler(ctx)
        var r: JSONObject? = null
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.optString("id") == id) { r = o; break }
        }
        r
    }

    fun marcarReenviado(ctx: Context, id: String) {
        synchronized(lock) {
            val a = ler(ctx)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (o.optString("id") == id) { o.put("re", true); break }
            }
            Prefs.set(ctx, "hist", a.toString())
        }
    }

    /** Quando a fila é limpa à mão, o que estava por enviar passa a falhado (e pode ser reenviado). */
    fun fecharPendentes(ctx: Context) {
        synchronized(lock) {
            val a = ler(ctx)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (o.optString("st") == "pendente") o.put("st", "falhado").put("resp", "Fila limpa à mão")
            }
            Prefs.set(ctx, "hist", a.toString())
        }
    }

    fun limpar(ctx: Context) {
        synchronized(lock) { Prefs.set(ctx, "hist", "[]") }
    }

    fun json(ctx: Context): String = synchronized(lock) { ler(ctx).toString() }

    /** O servidor respondeu 2xx mas a dizer que recusou? (ex.: {"status":false,...}) */
    fun recusou(resp: String): Boolean {
        val t = resp.lowercase().replace(" ", "")
        return t.contains("\"status\":false") || t.contains("\"ok\":false") ||
            t.contains("\"sucesso\":false") || t.contains("\"success\":false")
    }
}
