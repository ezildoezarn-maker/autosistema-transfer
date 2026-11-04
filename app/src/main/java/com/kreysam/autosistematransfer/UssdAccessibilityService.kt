package com.kreysam.autosistematransfer

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class Botao(val texto: String, val id: String, val no: AccessibilityNodeInfo)

/** O que está escrito no diálogo USSD que aparece no ecrã. */
class Dialogo(
    val pacote: String,
    val texto: String,
    val input: AccessibilityNodeInfo?,
    val botoes: List<Botao>
) {
    val assinatura: String
        get() = texto + "|" + (if (input != null) "I" else "-") + "|" + botoes.joinToString(",") { it.texto }
}

/**
 * Só dá "olhos e mãos" ao motor (Engine): ler o diálogo USSD, escrever no campo e carregar nos botões.
 * Não decide nada sozinho e só é usado enquanto há um pedido em curso.
 */
class UssdAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: UssdAccessibilityService? = null

        private val ENVIAR = Regex("^(send|enviar|ok|responder|reply|submit|avancar|seguinte|continuar|confirmar|next)$")
        private val FECHAR = Regex("^(ok|fechar|close|dismiss|cancelar|cancel|sair|exit|terminar|done)$")
        private val CANCELAR = Regex("^(cancelar|cancel|fechar|close|dismiss|sair|exit)$")
    }

    override fun onServiceConnected() {
        instance = this
        Reg.log(applicationContext, "♿ Serviço de acessibilidade ligado")
        // se o app estava "Ligado", garante que o serviço dos pedidos está a correr
        try {
            if (Prefs.get(applicationContext, "ativo", "0") == "1" && !TransferService.vivo) {
                Compat.iniciarServico(applicationContext, Intent(applicationContext, TransferService::class.java))
            }
        } catch (e: Exception) {
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val p = event?.packageName?.toString() ?: return
        if (p != packageName && p != "com.android.systemui") Estado.ultimoPacote = p
    }

    // ------------------------------------------------------------------ ler

    /** Devolve o diálogo USSD que está no ecrã agora, ou null. */
    fun ler(): Dialogo? {
        val raizes = ArrayList<AccessibilityNodeInfo>()
        try {
            val r = rootInActiveWindow
            if (r != null) raizes.add(r)
        } catch (e: Exception) {
        }
        try {
            val ws = windows
            if (ws != null) {
                for (w in ws) {
                    val r = w.root
                    if (r != null) raizes.add(r)
                }
            }
        } catch (e: Exception) {
        }
        for (r in raizes) {
            val pkg = r.packageName?.toString() ?: continue
            if (pkg == packageName || pkg == "com.android.systemui") continue
            val d = analisar(r, pkg)
            if (d != null) return d
        }
        return null
    }

    private fun analisar(raiz: AccessibilityNodeInfo, pkg: String): Dialogo? {
        val textos = ArrayList<String>()
        val botoes = ArrayList<Botao>()
        val achados = arrayOfNulls<AccessibilityNodeInfo>(1)
        var ehCaixa = false

        fun visitar(n: AccessibilityNodeInfo?, prof: Int) {
            if (n == null || prof > 30) return
            val cls = n.className?.toString() ?: ""
            val id = n.viewIdResourceName ?: ""
            val txt = n.text?.toString()?.trim() ?: ""
            if (id == "android:id/message" || id.startsWith("android:id/button")) ehCaixa = true
            if (cls.endsWith("EditText") || n.isEditable) {
                if (achados[0] == null) achados[0] = n
            } else if (cls.endsWith("Button") || id.startsWith("android:id/button")) {
                if (txt.isNotEmpty()) botoes.add(Botao(txt, id, n))
            } else if (txt.isNotEmpty() && (cls.endsWith("TextView") || id == "android:id/message")) {
                textos.add(txt)
            }
            for (i in 0 until n.childCount) visitar(n.getChild(i), prof + 1)
        }

        visitar(raiz, 0)
        val input = achados[0]
        // sem campo e sem botões = ecrã de "a executar..." ou outra coisa: ainda não há diálogo para tratar
        if (input == null && botoes.isEmpty()) return null
        val deTelefone = pkg.contains("phone") || pkg.contains("telecom") || pkg.contains("incallui") ||
            pkg.contains("dialer") || pkg.contains("ussd") || pkg.contains("telephony") || pkg.contains("mmi")
        if (!ehCaixa && !deTelefone) return null
        val texto = textos.joinToString("\n")
        if (texto.isEmpty() && input == null) return null
        return Dialogo(pkg, texto, input, botoes)
    }

    // ------------------------------------------------------------------ agir

    /** Escreve no campo de resposta e confirma que o texto ficou lá. */
    fun escrever(d: Dialogo, valor: String): Boolean {
        val no = d.input ?: return false
        try {
            no.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, valor)
            no.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            no.refresh()
            if ((no.text?.toString() ?: "") == valor) return true
        } catch (e: Exception) {
        }
        // plano B: limpar o campo e colar
        try {
            val vazio = Bundle()
            vazio.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            no.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, vazio)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("ussd", valor))
            no.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            no.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            no.refresh()
            return (no.text?.toString() ?: "") == valor
        } catch (e: Exception) {
            return false
        }
    }

    fun clicarEnviar(d: Dialogo): Boolean {
        val b = d.botoes.firstOrNull { ENVIAR.matches(Txt.norm(it.texto)) }
            ?: d.botoes.firstOrNull { it.id == "android:id/button1" }
            ?: return false
        return try {
            b.no.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (e: Exception) {
            false
        }
    }

    /** Fecha o diálogo (OK / Cancelar) ou, se não houver botão, carrega em "Voltar". */
    /**
     * Se o ecrã está bloqueado, tenta desbloquear durante até ~25 s, com várias formas e sem desistir à primeira:
     *  1) desliza para cima (espera o ecrã "acordar" antes, que é quando muitos telefones ignoram o gesto);
     *  2) abre um ecrã invisível que pede ao Android para dispensar o bloqueio "Deslizar"/"Nenhum";
     *  3) desliza mais devagar e mais longe; e se houver PIN guardado, escreve-o no teclado do bloqueio.
     * Com padrão ou impressão digital NÃO consegue. Devolve true se o telefone ficou desbloqueado.
     */
    fun desbloquear(): Boolean {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
        if (!km.isKeyguardLocked) return true
        val pin = Prefs.get(applicationContext, "pinTelefone").filter { it.isDigit() }
        val fim = System.currentTimeMillis() + 25_000L
        var tentativa = 0
        while (km.isKeyguardLocked && System.currentTimeMillis() < fim) {
            tentativa++
            // deixa o ecrã acordar, mas sai logo que o bloqueio desaparecer (não espera tempo fixo)
            if (esperarAberto(km, if (tentativa == 1) 500L else 300L)) break
            when (tentativa % 3) {
                1 -> deslizar(250, 0.85f, 0.15f)
                2 -> abrirDesbloqueio()
                else -> deslizar(500, 0.95f, 0.08f)
            }
            if (esperarAberto(km, 1400L)) break
            if (pin.length >= 4 && digitarPin(pin)) {
                if (esperarAberto(km, 1000L)) break
            }
        }
        if (!km.isKeyguardLocked) Reg.log(applicationContext, "🔓 Desbloqueado (tentativa $tentativa)")
        return !km.isKeyguardLocked
    }

    /** Espera até `ms` milissegundos, mas devolve true mal o telefone fique desbloqueado (verifica de 100 em 100 ms). */
    private fun esperarAberto(km: android.app.KeyguardManager, ms: Long): Boolean {
        val fim = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < fim) {
            if (!km.isKeyguardLocked) return true
            Thread.sleep(100)
        }
        return !km.isKeyguardLocked
    }

    /** Desliza para cima e espera o Android dizer que o gesto terminou. */
    private fun deslizar(duracaoMs: Long, de: Float, ate: Float) {
        try {
            val dm = resources.displayMetrics
            val x = dm.widthPixels / 2f
            val p = android.graphics.Path()
            p.moveTo(x, dm.heightPixels * de)
            p.lineTo(x, dm.heightPixels * ate)
            val g = android.accessibilityservice.GestureDescription.Builder()
                .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, duracaoMs))
                .build()
            val espera = java.util.concurrent.CountDownLatch(1)
            val ok = dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: android.accessibilityservice.GestureDescription?) {
                    espera.countDown()
                }

                override fun onCancelled(gestureDescription: android.accessibilityservice.GestureDescription?) {
                    espera.countDown()
                }
            }, null)
            if (ok) espera.await(3, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: Exception) {
        }
    }

    /** Abre um ecrã transparente que pede ao Android para dispensar o bloqueio simples. */
    private fun abrirDesbloqueio() {
        try {
            startActivity(
                Intent(applicationContext, DesbloqueioActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        } catch (e: Exception) {
        }
    }

    // ---------- teclado do PIN no ecrã de bloqueio ----------

    private fun raizesBloqueio(): List<AccessibilityNodeInfo> {
        val l = ArrayList<AccessibilityNodeInfo>()
        try {
            val ws = windows
            if (ws != null) for (w in ws) {
                val r = w.root ?: continue
                val pkg = r.packageName?.toString()?.lowercase() ?: ""
                if (pkg.contains("systemui") || pkg.contains("keyguard") || pkg.contains("lockscreen")) l.add(r)
            }
        } catch (e: Exception) {
        }
        return l
    }

    private fun acharNo(n: AccessibilityNodeInfo?, pred: (AccessibilityNodeInfo) -> Boolean, prof: Int = 0): AccessibilityNodeInfo? {
        if (n == null || prof > 25) return null
        if (pred(n)) return n
        for (i in 0 until n.childCount) {
            val r = acharNo(n.getChild(i), pred, prof + 1)
            if (r != null) return r
        }
        return null
    }

    private fun clicarNo(n: AccessibilityNodeInfo): Boolean {
        var x: AccessibilityNodeInfo? = n
        var i = 0
        while (x != null && i < 5) {
            if (x.isClickable && x.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            x = x.parent
            i++
        }
        return false
    }

    private fun digitarPin(pin: String): Boolean {
        try {
            for (c in pin) {
                var feito = false
                for (t in 0 until 6) {
                    for (r in raizesBloqueio()) {
                        val no = acharNo(r, { n ->
                            val tx = n.text?.toString()?.trim() ?: ""
                            val cd = n.contentDescription?.toString()?.trim() ?: ""
                            val id = n.viewIdResourceName ?: ""
                            (tx == c.toString() || cd == c.toString()) && (id.contains("key") || id.contains("digit") || n.isClickable || n.parent?.isClickable == true)
                        })
                        if (no != null && clicarNo(no)) { feito = true; break }
                    }
                    if (feito) break
                    Thread.sleep(400)
                }
                if (!feito) {
                    Reg.log(applicationContext, "🔒 Não encontrei a tecla '$c' do PIN no ecrã de bloqueio")
                    return false
                }
                Thread.sleep(180)
            }
            Thread.sleep(300)
            // algumas versões do Android precisam de carregar em "Enter"
            for (r in raizesBloqueio()) {
                val enter = acharNo(r, { n ->
                    val id = (n.viewIdResourceName ?: "").lowercase()
                    val cd = (n.contentDescription?.toString() ?: "").lowercase()
                    id.contains("key_enter") || id.contains("enter") || cd == "enter" || cd == "entrar" || cd == "confirmar" || cd == "ok"
                })
                if (enter != null && clicarNo(enter)) break
            }
            return true
        } catch (e: Exception) {
            Reg.log(applicationContext, "🔒 Erro ao digitar o PIN: ${e.message}")
            return false
        }
    }

    fun fechar(d: Dialogo?) {
        try {
            val b = d?.botoes?.firstOrNull { it.id == "android:id/button1" && FECHAR.matches(Txt.norm(it.texto)) }
                ?: d?.botoes?.firstOrNull { CANCELAR.matches(Txt.norm(it.texto)) }
                ?: d?.botoes?.firstOrNull { FECHAR.matches(Txt.norm(it.texto)) }
            if (b != null && b.no.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        } catch (e: Exception) {
        }
        performGlobalAction(GLOBAL_ACTION_BACK)
    }
}
