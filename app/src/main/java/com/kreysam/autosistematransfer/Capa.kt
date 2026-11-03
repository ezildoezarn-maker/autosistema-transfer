package com.kreysam.autosistematransfer

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/** Camada preta por cima da janela do USSD durante a consulta do número (opcional, precisa de "Mostrar sobre outras apps"). */
object Capa {
    fun pode(ctx: Context): Boolean = Settings.canDrawOverlays(ctx)

    fun mostrar(ctx: Context): View? {
        if (Prefs.get(ctx, "cobrirUssd", "0") != "1" || !pode(ctx)) return null
        var v: View? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val t = TextView(ctx)
                t.text = "A consultar o número…"
                t.setTextColor(Color.WHITE)
                t.gravity = Gravity.CENTER
                t.setBackgroundColor(Color.BLACK)
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    if (android.os.Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.OPAQUE
                )
                wm.addView(t, lp)
                v = t
            } catch (e: Exception) {
            }
            latch.countDown()
        }
        latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        return v
    }

    fun esconder(ctx: Context, v: View?) {
        if (v == null) return
        Handler(Looper.getMainLooper()).post {
            try {
                (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v)
            } catch (e: Exception) {
            }
        }
    }
}
