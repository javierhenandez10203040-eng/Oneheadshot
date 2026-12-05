package com.ayuda.botones

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var statusView: TextView
    private lateinit var logView: TextView

    @Suppress("DEPRECATION")
    private fun versionText(): String {
        return try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (_: Exception) {
            "?"
        }
    }

    // Datos del teléfono y de la versión de la app (sirven para saber qué se está probando)
    private fun deviceLine(): String =
        Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE +
            " (API " + Build.VERSION.SDK_INT + "), " + versionText()

    private fun statusText(): String {
        val svc = if (FireService.instance == null)
            "Servicio: APAGADO. Actívalo en Accesibilidad."
        else
            "Servicio: ENCENDIDO."
        val comp = when (FireService.verdict) {
            1 -> "Compatibilidad: BIEN. Este teléfono deja usar tu dedo mientras la app dispara."
            2 -> "Compatibilidad: LIMITADA. Este teléfono CORTA tu dedo cada vez que la app manda un toque virtual. " +
                "Es una limitación de este teléfono, no de tu configuración: el joystick puede soltarse solo."
            else -> "Compatibilidad: sin datos todavía. Mantén presionado el círculo verde unos segundos y vuelve aquí."
        }
        return svc + "\n" + comp + "\n" + deviceLine()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        fun modeText(): String =
            if (prefs.getInt("mode", 0) == 1)
                "Modo actual: MANTENER PRESIONADO. Toca para cambiar a toques seguidos."
            else
                "Modo actual: TOQUES SEGUIDOS (100 por segundo). Toca para cambiar a mantener presionado."

        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 80, 40, 40) }
        statusView = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, 24)
        }
        l.addView(statusView)
        l.addView(Button(this).apply {
            text = "Activar servicio de accesibilidad"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        l.addView(Button(this).apply {
            text = "Permisos y batería de esta app"
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + this@MainActivity.packageName)))
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Abre Ajustes, Apps, Botones extra", Toast.LENGTH_LONG).show()
                }
            }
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
                val body = FireService.logLines.joinToString("\n")
                val txt = if (body.isEmpty()) "" else deviceLine() + "\n" + body
                logView.text = if (txt.isEmpty()) "(vacío: primero mantén presionado el círculo verde y vuelve aquí)" else txt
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
                "1. Activa el servicio en Accesibilidad. Si el teléfono dice \"ajuste restringido\", toca el botón " +
                "\"Permisos y batería de esta app\", luego los tres puntos de arriba a la derecha y elige " +
                "\"Permitir ajustes restringidos\"; después vuelve a activar el servicio.\n" +
                "2. Toca el círculo gris que dice EDIT para entrar al modo edición.\n" +
                "3. Arrastra un círculo para moverlo. Debajo de cada uno hay un botón - para hacerlo más pequeño " +
                "y un botón + para hacerlo más grande (mantenlos presionados para cambiar más rápido).\n" +
                "4. Pon el círculo rojo (DISPARO) sobre el botón de disparo del juego. " +
                "No pongas el verde encima del rojo.\n" +
                "5. Toca OK al terminar. Las posiciones se guardan solas, una para vertical y otra para horizontal.\n\n" +
                "El círculo verde es un joystick con una bolita blanca en la parte de arriba. El punto donde pones el dedo " +
                "es el centro: mueve el dedo hacia arriba o hacia los lados de arriba (hasta 75 grados a cada lado) " +
                "y la bolita blanca se mueve igual. La bolita es la que manda: el círculo rojo la obedece, " +
                "se desplaza igual y el dedo virtual lo sigue. Lo que muevas hacia abajo se ignora. " +
                "Al soltar, todo vuelve a su lugar. Mientras lo mantengas presionado, el rojo se presiona solo.\n\n" +
                "Hay dos modos (el botón de arriba los cambia): TOQUES SEGUIDOS (100 por segundo) o MANTENER PRESIONADO " +
                "(un solo dedo virtual que se queda apretado en el rojo y se arrastra contigo). " +
                "Si el sistema corta el toque, la app lo vuelve a poner sola.\n\n" +
                "Para que el celular no cierre el servicio: en \"Permisos y batería de esta app\" pon la batería en " +
                "\"Sin restricciones\"."
        })
        setContentView(ScrollView(this).apply { addView(l) })
    }

    override fun onResume() {
        super.onResume()
        statusView.text = statusText()
    }
}
