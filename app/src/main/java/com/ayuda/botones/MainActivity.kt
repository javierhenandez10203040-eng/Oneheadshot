package com.ayuda.botones

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.media.projection.MediaProjectionManager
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
    private lateinit var lensBtn: Button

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

        fun sensTenths(): Int = prefs.getInt("sens", 10).coerceIn(10, 50)

        fun sensText(): String =
            "Sensibilidad del joystick verde: ×" + (sensTenths() / 10) + "." + (sensTenths() % 10) +
                " (×1 = la de siempre, ×5 = la máxima). Se aplica en el siguiente toque."

        fun lensOn(): Boolean = prefs.getInt("lens", 0) == 1 && LensCapture.projection != null

        fun lensText(): String =
            if (lensOn())
                "Lupa: ENCENDIDA. Toca para apagarla."
            else
                "Lupa: APAGADA. Toca para encender (Android pedirá permiso para capturar la pantalla: " +
                    "elige \"Una sola app\" y escoge el juego, que ya debe estar abierto)."

        fun zoomTenths(): Int = prefs.getInt("lensZ", 40).coerceIn(20, 100)

        fun zoomText(): String =
            "Aumento de la lupa: ×" + (zoomTenths() / 10) + "." + (zoomTenths() % 10) + " (de ×2 a ×10)"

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
        lensBtn = Button(this).apply {
            text = lensText()
            setOnClickListener {
                if (lensOn()) {
                    prefs.edit().putInt("lens", 0).apply()
                    startService(Intent(this@MainActivity, CaptureService::class.java).putExtra("stop", true))
                    FireService.instance?.lensRefresh()
                    text = lensText()
                } else {
                    try {
                        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        startActivityForResult(mgr.createScreenCaptureIntent(), 77)
                    } catch (t: Throwable) {
                        Toast.makeText(this@MainActivity, "No pude pedir el permiso de captura", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        l.addView(lensBtn)
        val zoomLabel = TextView(this).apply {
            textSize = 14f
            setPadding(0, 16, 0, 0)
            text = zoomText()
        }
        l.addView(zoomLabel)
        l.addView(SeekBar(this).apply {
            max = 16
            progress = (zoomTenths() - 20) / 5
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        prefs.edit().putInt("lensZ", 20 + p * 5).apply()
                        zoomLabel.text = zoomText()
                        FireService.instance?.lensRefresh()
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        l.addView(Button(this).apply {
            text = engineText()
            setOnClickListener {
                val next = (prefs.getInt("engine", 0) + 1) % 3
                prefs.edit().putInt("engine", next).apply()
                FireService.verdict = 0
                if (next >= 1) {
                    ShizukuLink.init()
                    ShizukuLink.tryBind(this@MainActivity)
                }
                text = engineText()
                statusView.text = statusText()
            }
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
                "3. Cada control tiene un recuadro punteado amarillo (es la zona que ocupa y donde recibe los toques) " +
                "y una bolita amarilla pegada a su esquina de arriba a la izquierda: arrastra esa bolita para moverlo, " +
                "así tu dedo no lo tapa. Debajo de cada uno hay un botón - para hacerlo más pequeño " +
                "y un botón + para hacerlo más grande (mantenlos presionados para cambiar más rápido). " +
                "Si la lupa está encendida, también tiene sus botones - y + para el tamaño (la lupa siempre " +
                "queda en el centro exacto de la pantalla).\n" +
                "4. Pon el círculo rojo (DISPARO) sobre el botón de disparo del juego. " +
                "No pongas el verde encima del rojo.\n" +
                "5. Toca OK al terminar. Las posiciones se guardan solas, una para vertical y otra para horizontal.\n\n" +
                "El verde es un joystick redondo como el botón de disparo del juego: pones el dedo donde quieras, " +
                "ese punto es el centro, y la bolita blanca sigue a tu dedo en cualquier dirección y se queda en " +
                "el borde del aro si te pasas. La bolita es la que manda: el círculo rojo la obedece, se desplaza " +
                "igual y el dedo virtual lo sigue. Al soltar, todo vuelve a su lugar. Mientras lo mantengas " +
                "presionado, el rojo se presiona solo.\n\n" +
                "SENSIBILIDAD: va de ×1 a ×5. Con ×5 la bolita llega al borde moviendo el dedo una quinta parte. " +
                "Se cambia con la barra de esta pantalla.\n\n" +
                "LUPA (experimental): círculo pequeño al centro de la pantalla con el juego aumentado de ×2 a ×10. " +
                "Para encenderla, abre primero el juego, vuelve aquí, toca \"Lupa\" y en la ventana de Android elige " +
                "\"Una sola app\" y el juego (así la lupa no se captura a sí misma). Si eliges \"Toda la pantalla\" " +
                "se verá borrosa y repetida. Algunos juegos bloquean la captura y se verá negra. Android pide el permiso " +
                "cada vez que la enciendas.\n\n" +
                "Hay dos modos (el botón de modo los cambia): TOQUES SEGUIDOS (100 por segundo) o MANTENER PRESIONADO " +
                "(un solo dedo virtual que se queda apretado en el rojo y se arrastra contigo). " +
                "Si el sistema corta el toque, la app lo vuelve a poner sola.\n\n" +
                "MODO AVANZADO (Shizuku, experimental): en vez del servicio de accesibilidad, el toque virtual lo manda " +
                "Shizuku con permisos de ADB, y eso evita que tu dedo y el toque virtual se cancelen entre sí. " +
                "Para usarlo: 1) arranca Shizuku con depuración inalámbrica (Android 11 o más; hay que repetirlo " +
                "después de cada reinicio); 2) toca \"Dar permiso a Shizuku\"; 3) cambia el motor a SHIZUKU. " +
                "Si tu teléfono corta tu dedo de todos modos, la app prueba otras identidades del dedo virtual " +
                "y lo anota en el registro.\n\n" +
                "TOQUE NATIVO (experimental, también con Shizuku): para teléfonos como algunos Sharp, donde el sistema " +
                "corta tu dedo con cualquier toque que venga de otro dispositivo. Aquí el dedo virtual se escribe directo " +
                "en la pantalla táctil, como si fuera otro dedo tuyo. Depende de que el teléfono lo permita: " +
                "el registro dice \"evdev: puedo escribir...\" si se pudo. Se recomienda el modo MANTENER PRESIONADO.\n\n" +
                "Para que el celular no cierre el servicio: en \"Permisos y batería de esta app\" pon la batería en " +
                "\"Sin restricciones\"."
        })
        setContentView(ScrollView(this).apply { addView(l) })
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != 77) return
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        if (res == RESULT_OK && data != null) {
            prefs.edit().putInt("lens", 1).apply()
            val i = Intent(this, CaptureService::class.java).putExtra("code", res).putExtra("data", data)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            lensBtn.text = "Lupa: ENCENDIDA. Toca para apagarla."
        } else {
            Toast.makeText(this, "Sin permiso de captura la lupa no se enciende", Toast.LENGTH_LONG).show()
        }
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
