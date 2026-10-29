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
