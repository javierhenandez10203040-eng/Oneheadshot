package com.ayuda.botones

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var logView: TextView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        fun modeText(): String =
            if (prefs.getInt("mode", 0) == 1)
                "Modo actual: MANTENER PRESIONADO (experimento). Toca para cambiar a toques seguidos."
            else
                "Modo actual: TOQUES SEGUIDOS. Toca para cambiar a mantener presionado (experimento)."

        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 80, 40, 40) }
        l.addView(Button(this).apply {
            text = "Activar servicio de accesibilidad"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        l.addView(Button(this).apply {
            text = modeText()
            setOnClickListener {
                prefs.edit().putInt("mode", if (prefs.getInt("mode", 0) == 1) 0 else 1).apply()
                text = modeText()
            }
        })
        l.addView(Button(this).apply {
            text = "Restablecer posiciones y tamaños"
            setOnClickListener {
                val s = FireService.instance
                if (s == null) {
                    Toast.makeText(this@MainActivity, "Primero activa el servicio de accesibilidad", Toast.LENGTH_LONG).show()
                } else {
                    s.resetLayout()
                    Toast.makeText(this@MainActivity, "Listo", Toast.LENGTH_SHORT).show()
                }
            }
        })
        l.addView(Button(this).apply {
            text = "Ver y copiar registro de diagnóstico"
            setOnClickListener {
                val txt = FireService.logLines.joinToString("\n")
                logView.text = if (txt.isEmpty()) "(vacío: primero presiona el círculo verde y vuelve aquí)" else txt
                if (txt.isNotEmpty()) {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("registro", txt))
                    Toast.makeText(this@MainActivity, "Registro copiado", Toast.LENGTH_SHORT).show()
                }
            }
        })
        logView = TextView(this).apply {
            textSize = 12f
            setTextIsSelectable(true)
        }
        l.addView(logView)
        l.addView(TextView(this).apply {
            textSize = 16f
            setPadding(0, 40, 0, 0)
            text = "Cómo se usa:\n\n" +
                "1. Activa el servicio en Accesibilidad.\n" +
                "2. Toca el círculo gris que dice EDIT para entrar al modo edición.\n" +
                "3. Arrastra un círculo para moverlo. Debajo de cada círculo hay un botón − para " +
                "hacerlo más pequeño y un botón + para hacerlo más grande (mantenlos presionados para cambiar más rápido).\n" +
                "4. Pon el círculo rojo (DISPARO) sobre el botón de disparo del juego. " +
                "No pongas el verde encima del rojo.\n" +
                "5. Toca OK al terminar. Las posiciones se guardan solas, una para vertical y otra para horizontal.\n\n" +
                "Usa el círculo verde como un joystick: el punto donde pones el dedo es el centro, así que el rojo no se mueve hasta que arrastres. " +
                "Se desplaza hacia donde arrastres el dedo y vuelve a su lugar al soltar. " +
                "Mientras lo mantengas presionado, el rojo se presiona solo.\n\n" +
                "Hay dos modos (el botón de arriba los cambia): TOQUES SEGUIDOS (100 por segundo) o MANTENER PRESIONADO " +
                "(un solo dedo virtual que se queda apretado en el rojo y se arrastra contigo). " +
                "Si el sistema corta el toque, la app lo vuelve a poner sola."
        })
        setContentView(ScrollView(this).apply { addView(l) })
    }
}
