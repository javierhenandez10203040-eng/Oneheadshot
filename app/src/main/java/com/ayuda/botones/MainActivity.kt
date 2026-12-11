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
import android.widget.SeekBar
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

    private fun shizukuText(): String {
        return when {
            !ShizukuLink.running() -> "Shizuku: apagado. Ábrelo y arráncalo con depuración inalámbrica."
            !ShizukuLink.granted() -> "Shizuku: encendido, falta darle permiso a esta app (botón de abajo)."
            ShizukuLink.ready() -> "Shizuku: LISTO (" + ShizukuLink.info + ")"
            else -> "Shizuku: permiso dado, conectando el servicio de toques..."
        }
    }

    private fun statusText(): String {
        val engine = getSharedPreferences("cfg", Context.MODE_PRIVATE).getInt("engine", 0)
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
        val shz = if (engine >= 1) "\n" + shizukuText() else ""
        return svc + "\n" + comp + shz + "\n" + deviceLine()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        fun modeText(): String =
            if (prefs.getInt("mode", 0) == 1)
                "Modo actual: MANTENER PRESIONADO. Toca para cambiar a toques seguidos."
            else
                "Modo actual: TOQUES SEGUIDOS (100 por segundo). Toca para cambiar a mantener presionado."

        fun engineText(): String =
            when (prefs.getInt("engine", 0)) {
                1 -> "Motor: SHIZUKU (avanzado, experimental). Toca para probar el TOQUE NATIVO."
                2 -> "Motor: TOQUE NATIVO (Shizuku + pantalla táctil, experimental; para teléfonos que cortan tu dedo). " +
                    "Toca para volver a ACCESIBILIDAD."
                else -> "Motor: ACCESIBILIDAD (normal). Toca para probar el modo avanzado con SHIZUKU."
            }

        prefs.edit().putInt("engine", 1).putInt("mode", 1).apply()
        fun sensTenths(): Int = prefs.getInt("sens", 10).coerceIn(10, 50)

        fun sensText(): String =
            "Sensibilidad del círculo rojo: ×" + (sensTenths() / 10) + "." + (sensTenths() % 10) +
                " (×1 = la de siempre, ×5 = la máxima). Se aplica en el siguiente toque."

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
        l.addView(TextView(this).apply {
            textSize = 14f
            setPadding(0, 24, 0, 0)
            text = "Motor: SHIZUKU (avanzado, experimental)"
        })
        val sensLabel = TextView(this).apply {
            textSize = 14f
            setPadding(0, 24, 0, 0)
            text = sensText()
        }
        l.addView(sensLabel)
        l.addView(SeekBar(this).apply {
            max = 40
            progress = sensTenths() - 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        prefs.edit().putInt("sens", 10 + p).apply()
                        sensLabel.text = sensText()
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        l.addView(Button(this).apply {
            text = "Dar permiso a Shizuku"
            setOnClickListener {
                ShizukuLink.init()
                if (!ShizukuLink.running()) {
                    Toast.makeText(this@MainActivity, "Primero arranca Shizuku", Toast.LENGTH_LONG).show()
                } else {
                    ShizukuLink.requestPermission()
                }
            }
        })
        l.addView(Button(this).apply {
            text = "Abrir Shizuku"
            setOnClickListener {
                val i = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                if (i == null) {
                    Toast.makeText(this@MainActivity, "No encuentro la app Shizuku; ábrela tú", Toast.LENGTH_LONG).show()
                } else {
                    startActivity(i)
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
        setContentView(ScrollView(this).apply { addView(l) })
    }

    override fun onResume() {
        super.onResume()
        try {
            ShizukuLink.init()
            ShizukuLink.onChange = { runOnUiThread { statusView.text = statusText() } }
            if (getSharedPreferences("cfg", Context.MODE_PRIVATE).getInt("engine", 0) >= 1) {
                ShizukuLink.tryBind(this)
            }
        } catch (_: Throwable) {
        }
        statusView.text = statusText()
    }

    override fun onPause() {
        super.onPause()
        try {
            ShizukuLink.onChange = null
        } catch (_: Throwable) {
        }
    }
}
