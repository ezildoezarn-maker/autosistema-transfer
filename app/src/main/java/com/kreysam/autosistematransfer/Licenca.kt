package com.kreysam.autosistematransfer

import android.content.Context
import android.provider.Settings
import android.util.Base64
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Aluguer: código AS1.aaaammdd.assinatura, preso a este telefone. */
object Licenca {
    private fun sp(c: Context) = c.getSharedPreferences("licenca", Context.MODE_PRIVATE)

    fun id(c: Context): String =
        Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID) ?: "sem-id"

    /** Data de fim (aaaammdd) se o código for verdadeiro e deste telefone; senão null. */
    private fun fim(c: Context, codigo: String): String? = try {
        val p = codigo.filterNot { it.isWhitespace() }.split(".")
        val pub = c.assets.open("chave_publica.txt").bufferedReader().use { it.readText().trim() }
        val chave = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(Base64.decode(pub, Base64.DEFAULT)))
        val s = Signature.getInstance("SHA256withECDSA")
        s.initVerify(chave)
        s.update("${id(c)}|${p[1]}".toByteArray())
        if (p.size == 3 && p[0] == "AS1" && s.verify(Base64.decode(p[2], Base64.URL_SAFE))) p[1] else null
    } catch (e: Exception) {
        null
    }

    /** Atrasar o relógio não devolve dias. */
    private fun hoje(c: Context): String {
        val visto = sp(c).getLong("visto", 0L)
        val agora = maxOf(System.currentTimeMillis(), visto)
        if (agora - visto > 60_000L) sp(c).edit().putLong("visto", agora).apply()
        return SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(agora))
    }

    fun validade(c: Context): String? = fim(c, sp(c).getString("codigo", "") ?: "")

    fun ativa(c: Context): Boolean {
        val f = validade(c) ?: return false
        return hoje(c) <= f
    }

    fun ativar(c: Context, codigo: String): Boolean {
        val f = fim(c, codigo) ?: return false
        if (hoje(c) > f) return false
        sp(c).edit().putString("codigo", codigo.filterNot { it.isWhitespace() }).apply()
        return true
    }
}
