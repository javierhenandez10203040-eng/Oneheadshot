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
                "Usa el círculo verde como un joystick: el punto donde pones el dedo es el centro, así que el rojo no se mueve hasta que arrastres. Se desplaza hacia donde arrastres el dedo y vuelve a su lugar al soltar. " +
                "Mientras lo mantengas presionado, el rojo recibe toques seguidos sin pausa (130 en 1.3 segundos, o sea 100 por segundo). Al subir, los dos círculos son más sensibles. " +
                "El círculo rojo se ilumina y se desplaza igual que el verde (si el verde sube, el rojo sube), y los toques caen donde queda el rojo. " +
                "El tamaño del rojo define qué tanto se mueve."
        })
        setContentView(l)
    }
}
