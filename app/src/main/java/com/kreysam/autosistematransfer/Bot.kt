package com.kreysam.autosistematransfer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Pedido que o bot manda ao telefone. */
class Pedido(
    val pedidoId: String,
    val numero: String,
    val mb: String,
    val sim: String,
    val cliente: String,
    val plano: String = "",   // "semanal" ou "mensal": é a ATIVAÇÃO DO PACOTE de um plano (paga com crédito), não um envio de megas
    val custo: String = "",   // custo do pacote em crédito (MT)
    val opcao: String = ""    // nº da opção do pacote no menu do USSD, se o bot a indicar (senão sai da tabela das definições)
)

/** Conversa com o bot: vai buscar pedidos e devolve o resultado (/finalizado ou /falha). */
object Bot {

    class Resp(val code: Int, val body: String)

    private val lockSaida = Any()

    /** Aceita "http://servidor:2006" e também uma URL maior (por exemplo .../webhook): fica só com o endereço base. */
    fun base(ctx: Context): String {
        val bruto = Prefs.get(ctx, "servidor").trim()
        if (bruto.isEmpty()) return ""
        return try {
            val u = URL(if (bruto.contains("://")) bruto else "http://$bruto")
            val porta = if (u.port > 0) ":${u.port}" else ""
            "${u.protocol}://${u.host}$porta"
        } catch (e: Exception) {
            bruto.trimEnd('/')
        }
    }

    fun telefone(ctx: Context): String =
        Prefs.get(ctx, "telefone", Def.TELEFONE).trim().ifEmpty { Def.TELEFONE }

    private fun http(ctx: Context, metodo: String, caminho: String, json: String?, leituraMs: Int): Resp {
        val b = base(ctx)
        if (b.isEmpty()) return Resp(-1, "Servidor do bot não configurado")
        return try {
            val c = URL(b + caminho).openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = leituraMs
            c.requestMethod = metodo
            val token = Prefs.get(ctx, "token").trim()
            if (token.isNotEmpty()) c.setRequestProperty("x-token", token)
            if (json != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val txt = (stream?.bufferedReader()?.use { it.readText() } ?: "").take(2000)
            c.disconnect()
            Resp(code, txt)
        } catch (e: Exception) {
            Resp(-1, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Comandos do painel recebidos na última pergunta ("numero", "saldo"). */
    @Volatile var comandos: List<String> = emptyList()

    /** Diz ao bot que número tem cada SIM. */
    fun enviarNumeros(ctx: Context) {
        val r = http(ctx, "POST", "/fone/${telefone(ctx)}/numeros", Numeros.todos(ctx).toString(), 20000)
        if (r.code !in 200..299) Reg.log(ctx, "⚠️ Não consegui enviar os números ao bot: ${r.code} ${r.body.take(80)}")
    }

    /** Pergunta ao bot se há um pedido para este telefone. */
    fun proximo(ctx: Context): Pair<Resp, Pedido?> {
        val marca = java.net.URLEncoder.encode(android.os.Build.MANUFACTURER ?: "", "UTF-8")
        val modelo = java.net.URLEncoder.encode(android.os.Build.MODEL ?: "", "UTF-8")
        val r = http(ctx, "GET", "/fone/${telefone(ctx)}/proximo?b=${Bat.nivel(ctx)}&c=${if (Bat.carregando(ctx)) 1 else 0}&m=$marca&d=$modelo", null, 8000)
        if (r.code !in 200..299) return Pair(r, null)
        return try {
            val o = JSONObject(r.body)
            val mb = o.optJSONObject("mb")
            val lim = o.optJSONObject("limite")
            if (mb != null || lim != null) {
                Prefs.set(
                    ctx, "espelho",
                    "MB: SIM1 ${mb?.opt("sim1") ?: "?"} · SIM2 ${mb?.opt("sim2") ?: "?"}  |  " +
                        "Limite: SIM1 ${lim?.opt("sim1") ?: "?"} · SIM2 ${lim?.opt("sim2") ?: "?"}"
                )
            }
            val cs = o.optJSONArray("cmds")
            comandos = if (cs == null) emptyList() else (0 until cs.length()).map { cs.optString(it) }
            val j = o.optJSONObject("job")
            val ehPlano = j != null && j.optBoolean("planoPacote", false)
            val pedido = if (j == null) null else Pedido(
                pedidoId = j.optString("pedidoId", ""),
                numero = j.optString("numero", "").filter { it.isDigit() }.takeLast(9),
                mb = ((if (ehPlano) j.opt("pacoteMB") else j.opt("quantidadeMB"))?.toString() ?: "").substringBefore('.').filter { it.isDigit() },
                sim = j.optString("simUsado", "SIM1").uppercase().replace(" ", ""),
                cliente = j.optString("cliente", ""),
                plano = if (ehPlano) j.optString("tipo", "").lowercase().trim() else "",
                custo = if (ehPlano) ((if (j.optString("tipo") == "saldo") j.opt("creditoMT") else j.opt("custoCredito"))?.toString() ?: "").substringBefore('.').filter { it.isDigit() } else "",
                opcao = if (ehPlano) j.optString("pacoteCodigo", "").filter { it.isDigit() } else ""
            )
            Pair(r, pedido)
        } catch (e: Exception) {
            Pair(Resp(-2, "Resposta inválida do bot: ${r.body.take(80)}"), null)
        }
    }

    /** O app está vivo mas em pausa: diz ao bot porquê (para ele avisar o grupo admin). */
    fun ping(ctx: Context, problema: String) {
        val p = java.net.URLEncoder.encode(problema.take(150), "UTF-8")
        http(ctx, "GET", "/fone/${telefone(ctx)}/ping?p=$p&b=${Bat.nivel(ctx)}&c=${if (Bat.carregando(ctx)) 1 else 0}", null, 8000)
    }

    /** O dono carregou em Parar: o bot não deve tratar isto como avaria. */
    fun avisarParado(ctx: Context) {
        http(ctx, "POST", "/fone/${telefone(ctx)}/parado", "{}", 8000)
    }

    // ---------- avisos por entregar (ficam guardados até o bot responder) ----------

    private fun lerSaida(ctx: Context): JSONArray = try {
        JSONArray(Prefs.get(ctx, "saida", "[]"))
    } catch (e: Exception) {
        JSONArray()
    }

    fun agendar(ctx: Context, tipo: String, p: Pedido, motivo: String) {
        synchronized(lockSaida) {
            val arr = lerSaida(ctx)
            arr.put(
                JSONObject().put("tipo", tipo).put("pedidoId", p.pedidoId)
                    .put("sim", p.sim).put("motivo", motivo)
            )
            Prefs.set(ctx, "saida", arr.toString())
        }
    }

    /** Diz ao bot o saldo de um SIM. Só o valor mais recente de cada SIM fica na fila. */
    fun agendarSaldo(ctx: Context, sim: String, mb: Double, estimado: Boolean, baixo: Boolean, texto: String = "") {
        synchronized(lockSaida) {
            val velho = lerSaida(ctx)
            val arr = JSONArray()
            for (i in 0 until velho.length()) {
                val o = velho.getJSONObject(i)
                if (!(o.optString("tipo") == "saldo" && o.optString("sim") == sim)) arr.put(o)
            }
            arr.put(
                JSONObject().put("tipo", "saldo").put("pedidoId", "").put("sim", sim)
                    .put("mb", mb).put("estimado", estimado).put("baixo", baixo).put("texto", texto.take(500))
            )
            Prefs.set(ctx, "saida", arr.toString())
        }
    }

    /** Diz ao bot que fornecemos MB a um número (o bot tira-os do SIM, sem contar como venda). */
    fun agendarForn(ctx: Context, id: String, sim: String, mb: Double, numero: String) {
        synchronized(lockSaida) {
            val arr = lerSaida(ctx)
            arr.put(
                JSONObject().put("tipo", "forn").put("pedidoId", id).put("sim", sim)
                    .put("mb", mb).put("numero", numero)
            )
            Prefs.set(ctx, "saida", arr.toString())
        }
    }

    fun pendentes(ctx: Context): Int = synchronized(lockSaida) { lerSaida(ctx).length() }

    fun limparSaida(ctx: Context) {
        synchronized(lockSaida) { Prefs.set(ctx, "saida", "[]") }
    }

    /** Entrega ao bot, por ordem, os /finalizado e /falha que ainda não chegaram. */
    fun enviarSaida(ctx: Context) {
        while (true) {
            val item: JSONObject = synchronized(lockSaida) {
                val a = lerSaida(ctx)
                if (a.length() == 0) null else a.getJSONObject(0)
            } ?: return

            val tipo = item.optString("tipo")
            val telNum: Any = telefone(ctx).toIntOrNull() ?: telefone(ctx)
            val corpo = JSONObject()
                .put("pedidoId", item.optString("pedidoId"))
                .put("telefone", telNum)
                .put("simUsado", item.optString("sim"))
            if (tipo == "saldo") {
                corpo.put("sim", item.optString("sim")).put("mb", item.optDouble("mb", 0.0))
                    .put("estimado", item.optBoolean("estimado")).put("baixo", item.optBoolean("baixo"))
                    .put("texto", item.optString("texto"))
            }
            if (tipo == "forn") {
                corpo.put("sim", item.optString("sim")).put("mb", item.optDouble("mb", 0.0)).put("numero", item.optString("numero"))
            }
            if (tipo == "falha" || tipo == "pacotefalha" || tipo == "limite") corpo.put("motivo", item.optString("motivo"))
            if (tipo == "bug") corpo.put("bug", true)   // os megas saíram, mas a Vodacom mostrou erro: o bot não conta a transferência
            if (tipo == "aviso") corpo.put("texto", item.optString("motivo"))

            val caminho = when (tipo) {
                "falha" -> "/falha"
                "limite" -> "/limite-atingido"      // o SIM atingiu o limite: o bot põe-no a 0 e usa o outro SIM
                "saldo" -> "/fone/${telefone(ctx)}/saldo"
                "forn" -> "/fone/${telefone(ctx)}/fornecimento"
                "aviso" -> "/fone/${telefone(ctx)}/aviso"   // só avisa o grupo admin; não mexe no pedido
                "bug" -> "/bug"                     // os megas saíram mas a Vodacom mostrou o erro do bug
                "pacoteok" -> "/pacote-ok"          // plano: o pacote foi ativado
                "pacotefalha" -> "/pacote-falha"    // plano: o pacote NÃO foi ativado
                else -> "/finalizado"
            }
            var r = http(ctx, "POST", caminho, corpo.toString(), 60000)
            // bot sem a rota /bug (versão antiga): usa o /finalizado com a marca de bug, que também funciona
            if (tipo == "bug" && r.code == 404) r = http(ctx, "POST", "/finalizado", corpo.toString(), 60000)
            // 2xx = entregue. 4xx (menos 408/429) = o bot recusou: não adianta repetir.
            val entregue = r.code in 200..299 || (r.code in 400..499 && r.code != 408 && r.code != 429)
            if (!entregue) {
                Estado.ultimoErroRede = "Aviso por entregar (${r.code} ${r.body.take(60)})"
                return
            }
            synchronized(lockSaida) {
                val a = lerSaida(ctx)
                if (a.length() > 0) a.remove(0)
                Prefs.set(ctx, "saida", a.toString())
            }
            // o bot responde 200 {"ok":false} quando não encontra o pedido (já fechado, reaberto, etc.)
            if (tipo == "saldo" || tipo == "forn") continue
            val ignorado = r.code in 200..299 && r.body.replace(" ", "").contains("\"ok\":false")
            Hist.botEstado(ctx, item.optString("pedidoId") + (if (tipo.startsWith("pacote")) "~pacote" else ""), if (ignorado) "ignorado" else if (r.code in 200..299) "entregue" else "recusado")
            Reg.log(ctx, "📨 $caminho ${item.optString("pedidoId")} → HTTP ${r.code}")
        }
    }
}
