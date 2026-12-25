package com.kreysam.autosistematransfer

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class AtivarActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val caixa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 120, 48, 48)
        }
        val texto = TextView(this).apply {
            textSize = 18f
            text = "Aluguer não activo\n\nEnvie este ID ao administrador:\n${Licenca.id(this@AtivarActivity)}\n"
        }
        val copiar = Button(this).apply { text = "Copiar ID" }
        val campo = EditText(this).apply { hint = "Cole aqui o código" }
        val activar = Button(this).apply { text = "Activar" }
        copiar.setOnClickListener {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("id", Licenca.id(this)))
        }
        activar.setOnClickListener {
            if (Licenca.ativar(this, campo.text.toString())) {
                Toast.makeText(this, "Activado até ${Licenca.validade(this)}", Toast.LENGTH_LONG).show()
                finish()
            } else {
                Toast.makeText(this, "Código inválido ou expirado", Toast.LENGTH_LONG).show()
            }
        }
        listOf(texto, copiar, campo, activar).forEach { caixa.addView(it) }
        setContentView(caixa)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        moveTaskToBack(true)
    }
}
