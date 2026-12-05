package com.ayuda.botones

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 80, 40, 40) }
        l.addView(Button(this).apply {
            text = "Activar servicio de accesibilidad"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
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
                "Usa el círculo verde como un joystick: se desplaza hacia donde arrastres el dedo y vuelve a su lugar al soltar. al presionarlo, el rojo recibe clics seguidos (unos 80 por segundo) justo debajo de él, mientras lo mantengas presionado." +
                "El círculo rojo se ilumina y se desplaza hacia donde vaya la bolita del verde (si sube, sube), y los clics caen donde queda el rojo. " +
                "El tamaño del rojo define qué tanto se mueve el dedo virtual dentro de él."
        })
        setContentView(l)
    }
}
