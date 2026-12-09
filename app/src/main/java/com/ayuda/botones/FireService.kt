package com.ayuda.botones

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.graphics.*
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout

// Medidas del cono verde, todo en píxeles. La bolita blanca descansa en la punta de abajo y su camino sube hasta arriba.
private fun coneBall(h: Float): Float = maxOf(h * 0.075f, 8f)
private fun coneRho(h: Float): Float = coneBall(h) * 1.35f

// Ancho de la ventana del cono según su alto y su apertura (grados a cada lado de la vertical)
private fun coneWidth(h: Float, deg: Float): Int {
    val len = h - 2f * coneRho(h)
    return Math.ceil(2.0 * (len * Math.sin(Math.toRadians(deg.toDouble())) + coneRho(h))).toInt()
}

// Alto máximo del cono para que no se salga de la pantalla ni a lo ancho ni a lo alto
private fun coneMaxH(sw: Int, sh: Int, deg: Float): Int =
    minOf(sh, (sw / (1.595 * Math.sin(Math.toRadians(deg.toDouble())) + 0.2025)).toInt())

class FireService : AccessibilityService() {

    companion object {
        var instance: FireService? = null

        // 0 = sin datos, 1 = compatible, 2 = el sistema corta el dedo real cuando la app manda un toque virtual
        var verdict = 0

        // Registro corto para saber qué pasa en cada toque (se ve desde la app)
        val logLines = ArrayList<String>()
        fun note(s: String) {
            logLines.add("" + (SystemClock.uptimeMillis() % 100000) + " " + s)
            if (logLines.size > 80) logLines.removeAt(0)
        }
    }

    // ===== AJUSTES (las posiciones y tamaños se cambian con el botón EDIT en pantalla) =====
    private val clicksPerSecond = 100   // modo toques: 130 toques en 1.3 segundos = 100 por segundo
    private val burstClicks = 10        // modo toques: toques que se mandan juntos en cada ráfaga
    private val tapMs = 5L              // modo toques: duración de cada toque en milisegundos
    private val dur = 40L               // modo mantener: duración de cada tramo del dedo virtual
    private val deadDp = 12f            // temblor del dedo que se ignora (dp, con sensibilidad x1)
    private val fullDp = 33f            // recorrido del dedo que lleva la bolita al final de su camino (dp, con sensibilidad x1)
    // ========================================================================================

    // Elementos: 0 = rojo (disparo), 1 = verde (joystick con bolita), 2 = botón EDIT
    private val defFx = floatArrayOf(0.85f, 0.40f, 0.06f)
    private val defFy = floatArrayOf(0.65f, 0.55f, 0.14f)
    private val defSz = intArrayOf(70, 120, 46)
    private val slaveIdx = 0
    private val masterIdx = 1
    private val gearIdx = 2
    private val lensIdx = 9   // número que usan los botones - y + de la lupa (no es un círculo)
    private var lensBox: LensBox? = null
    private var lensTv: TextureView? = null
    private var lensLp: WindowManager.LayoutParams? = null

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }
    private val pads = ArrayList<Pad>()
    private val lps = ArrayList<WindowManager.LayoutParams>()
    private var scrW = 0
    private var scrH = 0
    private var pre = "P"
    private var editing = false

    // Sensibilidad (x1 a x5) y apertura del cono (grados a cada lado de la vertical); se leen de los ajustes
    private var sensK = 1f
    private var coneDeg = 15f

    // Dedo virtual
    private var sx = 0f
    private var sy = 0f
    private var reach = 0f
    private var tx = 0f
    private var ty = 0f
    private var held = false
    private var holdMode = false
    private var gen = 0
    private var burstId = 0
    private var cancels = 0
    private var cuts = 0
    private var sentCount = 0
    private var lastDispatchAt = 0L
    private var pressAt = 0L
    private val burstRunnable = Runnable { burst() }

    // Motor avanzado: el toque virtual lo manda Shizuku (con permisos de ADB) y no el servicio de accesibilidad
    private var shz = false
    private var shzDev = 0
    private var shzCuts = 0
    private var shzCycles = 0
    private var lastEngine = -1
    private var shzInfoCount = 0
    private val devIds = intArrayOf(-1, 0, 9999)
    private var lastMoveSent = 0L
    private var shzMovePending = false
    private val shzMoveRunnable = Runnable {
        shzMovePending = false
        if (held && shz && holdMode) {
            lastMoveSent = SystemClock.uptimeMillis()
            lastDispatchAt = lastMoveSent
            ShizukuLink.touch(MotionEvent.ACTION_MOVE, tx, ty, shzId())
        }
    }
    private val pingRunnable = object : Runnable {
        override fun run() {
            if (held && shz) {
                ShizukuLink.ping()
                handler.postDelayed(this, 400L)
            }
        }
    }
    private var stroke: StrokeDescription? = null
    private var busy = false
    private var ending = false
    private var lx = 0f
    private var ly = 0f

    // Punto de la pantalla donde se puso el dedo sobre el verde (es el centro del joystick)
    private var gcx = 0f
    private var gcy = 0f

    // El círculo rojo se desplaza siguiendo a la bolita; sus actualizaciones se espacian para no cargar el sistema
    private var baseX = 0
    private var baseY = 0
    private var shifted = false
    private var redDirty = false
    private var lastRedAt = 0L
    private val redRunnable = Runnable { applyRed() }

    // Diferencia entre la posición de la ventana y la de la pantalla real (muesca, barras); se mide con el rojo quieto
    private var offX = 0
    private var offY = 0

    // Arrastre en modo edición
    private var sRawX = 0f
    private var sRawY = 0f
    private var sX = 0
    private var sY = 0

    // Botones de menos y más (2 por círculo: posición i*2 = menos, i*2+1 = más)
    private val ctrls = ArrayList<Btn>()
    private val ctrlLps = ArrayList<WindowManager.LayoutParams>()

    // Bolitas amarillas para mover cada control (una por círculo, pegada a la esquina de su recuadro)
    private val handles = ArrayList<MoveBall>()
    private val handleLps = ArrayList<WindowManager.LayoutParams>()
    private var repeatIdx = 0
    private var repeatDelta = 0
    private val repeater = object : Runnable {
        override fun run() {
            stepCtrl(repeatIdx, repeatDelta)
            handler.postDelayed(this, 110)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // Identidad del dedo virtual de Shizuku: -2 = toque nativo (evdev); si no, una de las 3 identidades que se prueban
    private fun shzId(): Int = if (lastEngine == 2) -2 else devIds[shzDev]

    private class Pad(c: Context, fc: Int, private val cone: Boolean) : View(c) {
        private val baseA = Color.alpha(fc)
        private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fc }
        private val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(170, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val ballP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val txtP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
        }
        // Recuadro punteado: es la zona que ocupa el control y donde recibe toques (solo se ve al editar)
        private val boxP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 255, 214, 0)
            style = Paint.Style.STROKE
            strokeWidth = 3f
            pathEffect = DashPathEffect(floatArrayOf(16f, 10f), 0f)
        }
        private val coneP = Path()
        private var coneW = -1
        private var coneH = -1
        private var coneD = -1f
        var label = ""
        var label2 = ""
        var showBall = false
        var edit = false
        var active = false
        var ox = 0f
        var oy = 0f
        var deg = 15f

        override fun onDraw(cv: Canvas) {
            fillP.alpha = if (active) minOf(255, baseA + 100) else baseA
            if (cone) drawCone(cv) else drawRound(cv)
            if (edit) cv.drawRect(2f, 2f, width - 2f, height - 2f, boxP)
        }

        private fun labels(cv: Canvas, cx: Float, cy: Float, size: Float) {
            if (label.isNotEmpty()) {
                txtP.textSize = size
                cv.drawText(label, cx, cy + size / 3f, txtP)
            }
            if (label2.isNotEmpty()) {
                txtP.textSize = size * 0.8f
                cv.drawText(label2, cx, cy + size * 1.5f, txtP)
            }
        }

        private fun drawRound(cv: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f - 3f
            cv.drawCircle(cx, cy, r, fillP)
            cv.drawCircle(cx, cy, r, ringP)
            if (showBall) {
                // Como el botón de disparo del juego: aro exterior, aro interior y la bolita que sigue al dedo
                cv.drawCircle(cx, cy, r * 0.62f, ringP)
                if (!edit) {
                    val br = r * 0.30f
                    val trav = r - br - 3f
                    cv.drawCircle(cx + ox * trav, cy + oy * trav, br, ballP)
                }
            }
            labels(cv, cx, cy, r * 0.35f)
        }

        private fun drawCone(cv: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (coneW != width || coneH != height || coneD != deg) buildCone()
            cv.drawPath(coneP, fillP)
            cv.drawPath(coneP, ringP)
            if (showBall && !edit) {
                // La bolita blanca descansa en la punta de abajo y sube por el cono (arriba y hacia los lados de arriba)
                val len = h - 2f * coneRho(h)
                cv.drawCircle(w / 2f + ox * len, h - coneRho(h) + oy * len, coneBall(h), ballP)
            }
            labels(cv, w / 2f, h * 0.42f, minOf(w * 0.16f, h * 0.08f))
        }

        // Contorno redondeado del cono: todos los puntos donde puede estar la bolita (un sector de círculo con la
        // punta abajo) más un margen. Se calcula con la "función de soporte" del sector cada 3 grados.
        private fun buildCone() {
            val w = width.toFloat()
            val h = height.toFloat()
            val rho = coneRho(h)
            val len = (h - 2f * rho).toDouble()
            val px = w / 2.0
            val py = h - rho.toDouble()
            val a = Math.toRadians(deg.toDouble())
            val rr = rho - 2.5f
            coneP.reset()
            var t = 0
            while (t < 360) {
                val th = Math.toRadians(t.toDouble())
                val ux = Math.cos(th)
                val uy = Math.sin(th)
                var ps = th + Math.PI / 2.0
                if (ps > Math.PI) ps -= 2.0 * Math.PI
                var bestPhi = -a
                var bestG = ux * Math.sin(-a) - uy * Math.cos(-a)
                val g2 = ux * Math.sin(a) - uy * Math.cos(a)
                if (g2 > bestG) {
                    bestG = g2
                    bestPhi = a
                }
                if (Math.abs(ps) <= a) {
                    val g3 = ux * Math.sin(ps) - uy * Math.cos(ps)
                    if (g3 > bestG) {
                        bestG = g3
                        bestPhi = ps
                    }
                }
                val tt = if (bestG > 0.0) len else 0.0
                val qx = (px + tt * Math.sin(bestPhi) + rr * ux).toFloat()
                val qy = (py - tt * Math.cos(bestPhi) + rr * uy).toFloat()
                if (t == 0) coneP.moveTo(qx, qy) else coneP.lineTo(qx, qy)
                t += 3
            }
            coneP.close()
            coneW = width
            coneH = height
            coneD = deg
        }
    }

    // Ventana redonda de la lupa: recorta el video de la pantalla en círculo y le pone aro y un puntito al centro
    private class LensBox(c: Context) : FrameLayout(c) {
        private val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        private val dotP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 255, 40, 40)
            style = Paint.Style.FILL
        }

        init {
            setBackgroundColor(Color.BLACK)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) {
                    o.setOval(0, 0, v.width, v.height)
                }
            }
            clipToOutline = true
        }

        override fun dispatchDraw(cv: Canvas) {
            super.dispatchDraw(cv)
            val cx = width / 2f
            val cy = height / 2f
            cv.drawCircle(cx, cy, minOf(cx, cy) - 3f, ringP)
            cv.drawCircle(cx, cy, 3f, dotP)
        }
    }

    // Botón redondo con signo menos o más (se dibuja con líneas, no con texto); el naranja es el de la sensibilidad
    private class Btn(c: Context, private val plus: Boolean, tint: Int) : View(c) {
        private val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint }
        private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 6f
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(cv: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f - 2f
            cv.drawCircle(cx, cy, r, bgP)
            cv.drawCircle(cx, cy, r, lineP)
            val a = r * 0.45f
            cv.drawLine(cx - a, cy, cx + a, cy, lineP)
            if (plus) cv.drawLine(cx, cy - a, cx, cy + a, lineP)
        }
    }

    // Bolita amarilla para mover un control: va pegada a la esquina de su recuadro y se arrastra con el dedo
    private class MoveBall(c: Context) : View(c) {
        private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(240, 255, 214, 0) }
        private val edgeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 40, 40, 40)
            style = Paint.Style.STROKE
            strokeWidth = 4f
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(cv: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f - 3f
            cv.drawCircle(cx, cy, r, fillP)
            cv.drawCircle(cx, cy, r, edgeP)
            val a = r * 0.5f
            cv.drawLine(cx - a, cy, cx + a, cy, edgeP)
            cv.drawLine(cx, cy - a, cx, cy + a, edgeP)
        }
    }

    // Tamaño real de la pantalla en este momento (cambia al girar el celular)
    @Suppress("DEPRECATION")
    private fun screen(): Pair<Int, Int> {
        val m = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(m)
        return Pair(m.widthPixels, m.heightPixels)
    }

    private fun newParams(w: Int, h: Int, touch: Boolean): WindowManager.LayoutParams {
        // FLAG_SPLIT_TOUCH: sin esto, si un dedo ya toca otra ventana (o el primer dedo toca esta), los demás dedos
        // no pueden repartirse entre ventanas: el dedo virtual nunca llegaría al juego y el control dejaría de
        // recibir tu dedo mientras tocas el juego con el otro pulgar.
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
        if (!touch) f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val lp = WindowManager.LayoutParams(w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, f, PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        // Que las coordenadas de la ventana coincidan con las de la pantalla aunque haya muesca o cámara
        if (Build.VERSION.SDK_INT >= 30) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        return lp
    }

    private fun addPad(v: Pad, pw: Int, ph: Int, x: Int, y: Int, touch: Boolean) {
        val lp = newParams(pw, ph, touch)
        lp.x = x
        lp.y = y
        wm.addView(v, lp)
        pads.add(v)
        lps.add(lp)
    }

    private fun clearViews() {
        shifted = false
        removeCtrls()
        pads.forEach { try { wm.removeView(it) } catch (_: Exception) {} }
        pads.clear()
        lps.clear()
    }

    private fun resetTouch() {
        releaseNow()
        releaseShz()
        gen++
        held = false
        busy = false
        stroke = null
        ending = false
        handler.removeCallbacks(burstRunnable)
        restoreRed()
    }

    private fun buildViews() {
        clearViews()
        offX = 0
        offY = 0
        val (w, h) = screen()
        scrW = w
        scrH = h
        pre = if (w > h) "L" else "P"
        coneDeg = prefs.getInt("cone", 15).toFloat()
        val fills = intArrayOf(
            Color.argb(110, 255, 0, 0),
            Color.argb(90, 0, 200, 0),
            Color.argb(120, 70, 70, 70)
        )
        for (i in 0..2) {
            val fx = prefs.getFloat(pre + i + "x", defFx[i])
            val fy = prefs.getFloat(pre + i + "y", defFy[i])
            // El tamaño guardado es el diámetro
            var ph = dp(prefs.getInt(pre + i + "s", defSz[i]))
            if (i == masterIdx) ph = ph.coerceIn(dp(60), maxOf(dp(60), minOf(w, h)))
            val pw = ph
            val pad = Pad(this, fills[i], false)
            pad.deg = coneDeg
            pad.showBall = (i == masterIdx)
            pad.label = if (i == gearIdx) "EDIT" else ""
            pad.setOnTouchListener { _, e -> onPadTouch(i, e); true }
            addPad(pad, pw, ph, (w * fx - pw / 2f).toInt(), (h * fy - ph / 2f).toInt(), i != slaveIdx)
        }
        editing = false
        lensRemove()
        lensApply()
    }

    override fun onServiceConnected() {
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        instance = this
        note("servicio listo: " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE +
            " (API " + Build.VERSION.SDK_INT + "), trazos maximos " + GestureDescription.getMaxStrokeCount())
        try {
            ShizukuLink.init()
            if (prefs.getInt("engine", 0) == 1) ShizukuLink.tryBind(this)
        } catch (t: Throwable) {
            note("shizuku: no disponible (" + t.javaClass.simpleName + ")")
        }
        resetTouch()
        buildViews()
    }

    // Al girar la pantalla, se vuelven a calcular las posiciones de los círculos
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::wm.isInitialized) return
        resetTouch()
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ buildViews() }, 200)
    }

    // Lo llama el botón "Restablecer" de la app: solo borra posiciones y tamaños (el modo, el motor,
    // la sensibilidad y la apertura del cono se quedan como estaban)
    fun resetLayout() {
        handler.post {
            val ed = prefs.edit()
            for (p in arrayOf("P", "L")) {
                for (i in 0..2) {
                    ed.remove(p + i + "x")
                    ed.remove(p + i + "y")
                    ed.remove(p + i + "s")
                }
            }
            ed.apply()
            resetTouch()
            buildViews()
        }
    }

    // Lo llama la app cuando cambia algo que se ve (por ejemplo la apertura del cono)
    fun reload() {
        handler.post {
            resetTouch()
            buildViews()
        }
    }

    // ===== Toques sobre los círculos =====
    private fun onPadTouch(i: Int, e: MotionEvent) {
        if (pads.size < 3) return
        if (editing) {
            editTouch(i, e)
            return
        }
        if (i == gearIdx) {
            if (e.actionMasked == MotionEvent.ACTION_UP && e.eventTime - e.downTime < 500) setEdit(true)
            return
        }
        if (i != masterIdx) return
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // El punto donde pones el dedo es el centro del joystick
                gcx = e.rawX
                gcy = e.rawY
                pressAt = SystemClock.uptimeMillis()
                down()
                steer(e)
            }
            MotionEvent.ACTION_MOVE -> steer(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val cancel = e.actionMasked == MotionEvent.ACTION_CANCEL
                val now = SystemClock.uptimeMillis()
                if (cancel && held && now - lastDispatchAt < 100) {
                    // El sistema cortó el dedo real justo después de mandar un toque virtual
                    if (shz && lastEngine == 2) {
                        shzCuts++
                        note("verde CANCEL [toque nativo]: el sistema cortó tu dedo")
                        if (shzCuts >= 2) {
                            shzCuts = 0
                            verdict = 2
                            note("toque nativo: este teléfono también corta tu dedo con este método")
                        }
                    } else if (shz) {
                        shzCuts++
                        note("verde CANCEL [shizuku, identidad " + devIds[shzDev] + "]: el sistema cortó tu dedo")
                        if (shzCuts >= 2) {
                            shzCuts = 0
                            shzCycles++
                            if (shzCycles >= devIds.size) {
                                verdict = 2
                                note("shizuku: ninguna identidad evitó el corte; este teléfono solo deja un dedo a la vez")
                            } else {
                                shzDev = (shzDev + 1) % devIds.size
                                note("shizuku: pruebo otra identidad del dedo virtual: " + devIds[shzDev])
                            }
                        }
                    } else {
                        cuts++
                        if (cuts >= 2) verdict = 2
                        note("verde CANCEL: el sistema cortó tu dedo justo después de un toque virtual")
                    }
                } else {
                    if (!cancel && now - pressAt > 400 && verdict != 2) verdict = 1
                    note(if (cancel) "verde CANCEL" else "verde UP (soltaste)")
                }
                showPress(0f, 0f, false)
                up()
            }
        }
    }

    // Convierte el movimiento del dedo en la salida de la bolita dentro del cono: solo hacia arriba y hacia los lados
    // de arriba. El punto donde pusiste el dedo es el centro. La sensibilidad (x1 a x5) divide el recorrido del dedo
    // que hace falta: con x1 es la de siempre, con x5 la bolita llega al final con una quinta parte del movimiento.
    private fun steer(e: MotionEvent) {
        if (pads.size < 3) return
        val d = resources.displayMetrics.density
        val dead = deadDp * d / sensK
        val full = fullDp * d / sensK
        val dx = e.rawX - gcx
        val dy = e.rawY - gcy
        val dist = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        var ox = 0f
        var oy = 0f
        if (dist >= dead) {
            // Como el botón de disparo del juego: la bolita sigue al dedo desde donde lo apoyaste, en cualquier
            // dirección, y se queda en el borde del aro si te pasas
            val m = dist / full
            val f = if (m > 1f) 1f / m else 1f
            ox = dx / full * f
            oy = dy / full * f
        }
        showPress(ox, oy, true)
        move(sx + ox * reach, sy + oy * reach)
    }

    // La bolita del verde se mueve, y el rojo se ilumina y se desplaza igual que ella
    private fun showPress(ox: Float, oy: Float, on: Boolean) {
        if (pads.size < 3) return
        val m = pads[masterIdx]
        val s = pads[slaveIdx]
        m.ox = ox
        m.oy = oy
        m.active = on
        s.active = on
        m.invalidate()
        s.invalidate()
        if (on) shiftRed(ox, oy) else restoreRed()
    }

    private fun applyRed() {
        redDirty = false
        lastRedAt = SystemClock.uptimeMillis()
        if (lps.size < 3) return
        try { wm.updateViewLayout(pads[slaveIdx], lps[slaveIdx]) } catch (_: Exception) {}
    }

    private fun shiftRed(ox: Float, oy: Float) {
        if (lps.size < 3) return
        val lp = lps[slaveIdx]
        if (!shifted) {
            baseX = lp.x
            baseY = lp.y
        }
        val nx = baseX + Math.round(ox * reach)
        val ny = baseY + Math.round(oy * reach)
        if (nx == lp.x && ny == lp.y) return
        lp.x = nx
        lp.y = ny
        shifted = true
        val wait = 16L - (SystemClock.uptimeMillis() - lastRedAt)
        if (wait <= 0L) {
            handler.removeCallbacks(redRunnable)
            applyRed()
        } else if (!redDirty) {
            redDirty = true
            handler.postDelayed(redRunnable, wait)
        }
    }

    private fun restoreRed() {
        if (!shifted || lps.size < 3) return
        handler.removeCallbacks(redRunnable)
        redDirty = false
        val lp = lps[slaveIdx]
        lp.x = baseX
        lp.y = baseY
        shifted = false
        lastRedAt = SystemClock.uptimeMillis()
        try { wm.updateViewLayout(pads[slaveIdx], lp) } catch (_: Exception) {}
    }

    // ===== Modo edición: cada control muestra su recuadro punteado (lo que ocupa y donde recibe toques) y una bolita
    // amarilla pegada a la esquina de arriba a la izquierda: se arrastra esa bolita para mover el control, así el dedo
    // no lo tapa. El tamaño se cambia con los botones - y +; el verde tiene además dos botones naranjas de sensibilidad =====
    private fun sensText(): String {
        val t = prefs.getInt("sens", 10).coerceIn(10, 50)
        return "" + t / 10 + "." + t % 10
    }

    private fun setEdit(on: Boolean) {
        if (pads.size < 3) return
        resetTouch()
        editing = on
        for (i in 0..2) {
            val lp = lps[i]
            var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
            if (i == slaveIdx && !on) f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            lp.flags = f
            val pad = pads[i]
            pad.edit = on
            pad.active = false
            pad.ox = 0f
            pad.oy = 0f
            pad.label = when {
                i == gearIdx -> if (on) "OK" else "EDIT"
                on && i == slaveIdx -> "DISPARO"
                on -> "JOYSTICK"
                else -> ""
            }
            pad.label2 = ""
            pad.invalidate()
            try { wm.updateViewLayout(pad, lp) } catch (_: Exception) {}
        }
        if (on) addCtrls() else removeCtrls()
    }

    private fun addCtrls() {
        removeCtrls()
        val b = dp(40)
        val dark = Color.argb(230, 30, 30, 30)
        // Tamaño: 2 botones por círculo (posición i*2 = menos, i*2+1 = más)
        for (i in 0..2) {
            for (k in 0..1) {
                val v = Btn(this, k == 1, dark)
                val delta = if (k == 1) 1 else -1
                v.setOnTouchListener { _, e -> onCtrlTouch(i, delta, e); true }
                val lp = newParams(b, b, true)
                wm.addView(v, lp)
                ctrls.add(v)
                ctrlLps.add(lp)
            }
        }
        // Lupa: posiciones 6 (menos) y 7 (más); solo se ven si la lupa está encendida
        for (k in 0..1) {
            val v = Btn(this, k == 1, dark)
            val delta = if (k == 1) 1 else -1
            v.setOnTouchListener { _, e -> onCtrlTouch(lensIdx, delta, e); true }
            val lp = newParams(b, b, true)
            wm.addView(v, lp)
            ctrls.add(v)
            ctrlLps.add(lp)
        }
        // Las bolitas para mover se agregan al final para quedar por encima de los demás botones
        val hs = dp(44)
        for (i in 0..2) {
            val v = MoveBall(this)
            v.setOnTouchListener { _, e -> onMoveTouch(i, e); true }
            val lp = newParams(hs, hs, true)
            wm.addView(v, lp)
            handles.add(v)
            handleLps.add(lp)
        }
        for (i in 0..2) placeCtrls(i)
        placeLens()
    }

    private fun removeCtrls() {
        handler.removeCallbacks(repeater)
        ctrls.forEach { try { wm.removeView(it) } catch (_: Exception) {} }
        ctrls.clear()
        ctrlLps.clear()
        handles.forEach { try { wm.removeView(it) } catch (_: Exception) {} }
        handles.clear()
        handleLps.clear()
    }

    // Pone los botones debajo del círculo (o arriba si no hay espacio) y la bolita de mover en la esquina de arriba
    // a la izquierda de su recuadro
    private fun placeCtrls(i: Int) {
        if (ctrls.size < 8 || handles.size < 3 || i >= lps.size) return
        val lp = lps[i]
        val b = dp(40)
        val gap = dp(8)
        val total = b * 2 + gap
        var x = lp.x + lp.width / 2 - total / 2
        var y = lp.y + lp.height + dp(6)
        if (y + b > scrH) y = lp.y - dp(6) - b
        x = x.coerceIn(0, maxOf(0, scrW - total))
        y = y.coerceIn(0, maxOf(0, scrH - b))
        for (k in 0..1) {
            val c = ctrlLps[i * 2 + k]
            c.x = x + k * (b + gap)
            c.y = y
            try { wm.updateViewLayout(ctrls[i * 2 + k], c) } catch (_: Exception) {}
        }
        val hl = handleLps[i]
        val hs = hl.width
        hl.x = (lp.x - hs * 3 / 4).coerceIn(0, maxOf(0, scrW - hs))
        hl.y = (lp.y - hs * 3 / 4).coerceIn(0, maxOf(0, scrH - hs))
        try { wm.updateViewLayout(handles[i], hl) } catch (_: Exception) {}
    }

    // Cambia el tamaño del círculo i sin mover su centro (pasos de 10 dp, o de 4 dp si ya es chico).
    // En el verde (cono) el tamaño es el alto y el ancho sale del alto y de la apertura.
    private fun resizePad(i: Int, delta: Int) {
        if (i >= lps.size || i >= pads.size) return
        val lp = lps[i]
        val cx = lp.x + lp.width / 2f
        val cy = lp.y + lp.height / 2f
        val step = if (lp.height <= dp(40)) dp(4) else dp(10)
        val minSize = when (i) {
            slaveIdx -> dp(10)
            masterIdx -> dp(60)
            else -> dp(30)
        }
        val maxSize = minOf(scrW, scrH)
        val ns = (lp.height + delta * step).coerceIn(minSize, maxSize)
        lp.height = ns
        lp.width = ns
        lp.x = (cx - lp.width / 2f).toInt()
        lp.y = (cy - ns / 2f).toInt()
        try { wm.updateViewLayout(pads[i], lp) } catch (_: Exception) {}
        placeCtrls(i)
    }

    // Tamaño de la lupa (diámetro en dp)
    private fun resizeLens(delta: Int) {
        val cur = prefs.getInt("lensSize", 150)
        val step = if (cur <= 100) 5 else 10
        val max = (minOf(scrW, scrH) / resources.displayMetrics.density).toInt()
        prefs.edit().putInt("lensSize", (cur + delta * step).coerceIn(60, max)).apply()
        lensApply()
    }

    private fun stepCtrl(i: Int, delta: Int) {
        if (i == lensIdx) resizeLens(delta) else resizePad(i, delta)
    }

    private fun onCtrlTouch(i: Int, delta: Int, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                repeatIdx = i
                repeatDelta = delta
                stepCtrl(i, delta)
                handler.removeCallbacks(repeater)
                handler.postDelayed(repeater, 400)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(repeater)
                if (i < lps.size) savePad(i)
            }
        }
    }

    // Arrastrar la bolita amarilla mueve el control completo: el dedo queda en la esquina y el control se ve entero
    private fun onMoveTouch(i: Int, e: MotionEvent) {
        if (i >= lps.size || i >= pads.size) return
        val lp = lps[i]
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sRawX = e.rawX
                sRawY = e.rawY
                sX = lp.x
                sY = lp.y
            }
            MotionEvent.ACTION_MOVE -> {
                lp.x = (sX + (e.rawX - sRawX)).toInt().coerceIn(-lp.width / 2, scrW - lp.width / 2)
                lp.y = (sY + (e.rawY - sRawY)).toInt().coerceIn(-lp.height / 2, scrH - lp.height / 2)
                try { wm.updateViewLayout(pads[i], lp) } catch (_: Exception) {}
                placeCtrls(i)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> savePad(i)
        }
    }

    // En edición el cuerpo del círculo ya no se arrastra; solo el botón OK (el de EDIT) cierra la edición con un toque
    private fun editTouch(i: Int, e: MotionEvent) {
        if (i != gearIdx) return
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sRawX = e.rawX
                sRawY = e.rawY
            }
            MotionEvent.ACTION_UP -> {
                val moved = Math.hypot((e.rawX - sRawX).toDouble(), (e.rawY - sRawY).toDouble())
                if (moved < dp(12)) setEdit(false)
            }
        }
    }

    private fun savePad(i: Int) {
        val lp = lps[i]
        val cx = lp.x + lp.width / 2f
        val cy = lp.y + lp.height / 2f
        val d = resources.displayMetrics.density
        prefs.edit()
            .putFloat(pre + i + "x", cx / scrW)
            .putFloat(pre + i + "y", cy / scrH)
            .putInt(pre + i + "s", Math.round(lp.height / d))
            .apply()
    }

    // ===== Lupa =====
    // Lo llama la app o el servicio de captura cuando cambia algo de la lupa
    fun lensRefresh() {
        handler.post { lensApply() }
    }

    private fun lensRemove() {
        val b = lensBox ?: return
        try { LensCapture.display?.surface = null } catch (_: Throwable) {}
        try { wm.removeView(b) } catch (_: Exception) {}
        lensBox = null
        lensTv = null
        lensLp = null
    }

    private fun lensAttach(st: SurfaceTexture) {
        val mp = LensCapture.projection ?: return
        try {
            st.setDefaultBufferSize(scrW, scrH)
            val sf = Surface(st)
            val dpi = resources.displayMetrics.densityDpi
            val vd = LensCapture.display
            if (vd == null) {
                LensCapture.display = mp.createVirtualDisplay("lupa", scrW, scrH, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, sf, null, null)
                note("lupa: captura iniciada " + scrW + "x" + scrH)
            } else {
                vd.resize(scrW, scrH, dpi)
                vd.surface = sf
            }
        } catch (t: Throwable) {
            note("lupa: error de captura: " + t.javaClass.simpleName + " " + t.message)
        }
    }

    // Pone, quita o ajusta la lupa: círculo al centro exacto de la pantalla con el video aumentado de 2x a 10x
    private fun lensApply() {
        if (!::wm.isInitialized || scrW == 0) return
        val want = prefs.getInt("lens", 0) == 1 && LensCapture.projection != null
        if (!want) {
            lensRemove()
            if (editing) placeLens()
            return
        }
        val d = dp(prefs.getInt("lensSize", 150)).coerceIn(dp(60), maxOf(dp(60), minOf(scrW, scrH)))
        val zoom = prefs.getInt("lensZ", 40).coerceIn(20, 100) / 10f
        val box: LensBox
        val tv: TextureView
        val lp: WindowManager.LayoutParams
        val oldBox = lensBox
        val oldTv = lensTv
        val oldLp = lensLp
        if (oldBox == null || oldTv == null || oldLp == null) {
            box = LensBox(this)
            tv = TextureView(this)
            tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    lensAttach(st)
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
            box.addView(tv, FrameLayout.LayoutParams(scrW, scrH))
            lp = newParams(d, d, false)
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            lp.x = (scrW - d) / 2
            lp.y = (scrH - d) / 2
            try {
                wm.addView(box, lp)
            } catch (t: Throwable) {
                note("lupa: no pude crear la ventana (" + t.javaClass.simpleName + ")")
                return
            }
            lensBox = box
            lensTv = tv
            lensLp = lp
        } else {
            box = oldBox
            tv = oldTv
            lp = oldLp
            lp.width = d
            lp.height = d
            lp.x = (scrW - d) / 2
            lp.y = (scrH - d) / 2
            try { wm.updateViewLayout(box, lp) } catch (_: Exception) {}
        }
        // El video es de la pantalla completa; se agranda desde su centro y ese centro queda en el de la lupa
        tv.pivotX = scrW / 2f
        tv.pivotY = scrH / 2f
        tv.scaleX = zoom
        tv.scaleY = zoom
        tv.translationX = d / 2f - scrW / 2f
        tv.translationY = d / 2f - scrH / 2f
        box.invalidate()
        if (editing) placeLens()
    }

    // Botones - y + del tamaño de la lupa, debajo de ella (solo si está encendida)
    private fun placeLens() {
        if (ctrls.size < 8) return
        val on = lensBox != null
        val b = dp(40)
        val gap = dp(8)
        val d = lensLp?.width ?: 0
        val total = b * 2 + gap
        var x = (scrW - total) / 2
        var y = (scrH + d) / 2 + dp(6)
        if (y + b > scrH) y = (scrH - d) / 2 - dp(6) - b
        x = x.coerceIn(0, maxOf(0, scrW - total))
        y = y.coerceIn(0, maxOf(0, scrH - b))
        for (k in 0..1) {
            val c = ctrlLps[6 + k]
            c.x = x + k * (b + gap)
            c.y = y
            ctrls[6 + k].visibility = if (on) View.VISIBLE else View.GONE
            try { wm.updateViewLayout(ctrls[6 + k], c) } catch (_: Exception) {}
        }
    }

    // ===== Dedo virtual =====
    private fun down() {
        gen++
        holdMode = prefs.getInt("mode", 0) == 1
        sensK = prefs.getInt("sens", 10).coerceIn(10, 50) / 10f
        cancels = 0
        sentCount = 0
        // Posición REAL del círculo rojo en la pantalla (incluye el recorte de la cámara y las barras del sistema),
        // para que el dedo virtual caiga justo debajo del rojo y no corrido hacia un lado.
        // La diferencia ventana-pantalla solo se mide con el rojo quieto, porque justo después de moverlo
        // el sistema tarda unos milisegundos en acomodarlo.
        val s = pads[slaveIdx]
        val slp = lps[slaveIdx]
        val winX = if (shifted) baseX else slp.x
        val winY = if (shifted) baseY else slp.y
        if (!shifted && s.isAttachedToWindow && s.width > 0 && SystemClock.uptimeMillis() - lastRedAt > 150L) {
            val loc = IntArray(2)
            s.getLocationOnScreen(loc)
            val dx0 = loc[0] - slp.x
            val dy0 = loc[1] - slp.y
            if (Math.abs(dx0) < dp(150) && Math.abs(dy0) < dp(150)) {
                offX = dx0
                offY = dy0
            }
        }
        sx = (winX + offX + slp.width / 2f).coerceIn(0f, scrW - 1f)
        sy = (winY + offY + slp.height / 2f).coerceIn(0f, scrH - 1f)
        // El dedo virtual se mueve alrededor del centro del rojo, tanto como se desplaza el círculo
        reach = maxOf(slp.width / 2f * 0.65f, dp(12).toFloat())
        tx = sx
        ty = sy
        lx = sx
        ly = sy
        held = true
        ending = false
        busy = false
        stroke = null
        handler.removeCallbacks(burstRunnable)
        // ¿Este toque lo manda Shizuku o la accesibilidad?
        val engine = prefs.getInt("engine", 0)
        if (engine != lastEngine) {
            lastEngine = engine
            cuts = 0
            shzCuts = 0
            shzCycles = 0
            verdict = 0
        }
        shz = engine >= 1 && ShizukuLink.ready() && (engine == 1 || ShizukuLink.evOk)
        if (shz && engine == 2) {
            // El motor nativo necesita saber cómo está girada la pantalla para convertir las coordenadas
            @Suppress("DEPRECATION")
            val rot = wm.defaultDisplay.rotation
            ShizukuLink.evConfig(rot, scrW, scrH)
        }
        if (engine >= 1 && !shz) {
            ShizukuLink.tryBind(this)
            note(if (engine == 2 && ShizukuLink.ready())
                "toque nativo: no está disponible en este teléfono (mira las líneas evdev del registro), en este toque uso accesibilidad"
            else
                "shizuku: todavía no está listo, en este toque uso accesibilidad")
        }
        note("verde DOWN modo=" + (if (holdMode) "mantener" else "toques") +
            (if (shz) (if (lastEngine == 2) " [toque nativo]" else " [shizuku, identidad " + devIds[shzDev] + "]") else "") +
            " en " + sx.toInt() + "," + sy.toInt())
        if (shz) {
            lastDispatchAt = SystemClock.uptimeMillis()
            if (holdMode) ShizukuLink.touch(MotionEvent.ACTION_DOWN, sx, sy, shzId())
            else ShizukuLink.taps(true, sx, sy, 1000 / clicksPerSecond, shzId())
            handler.removeCallbacks(pingRunnable)
            handler.postDelayed(pingRunnable, 400L)
        } else if (holdMode) {
            holdStart()
        } else {
            burst()
        }
    }

    // Solo guarda hacia dónde apunta la bolita; el dedo virtual o la siguiente ráfaga usan esa posición
    private fun move(x: Float, y: Float) {
        tx = x.coerceIn(0f, scrW - 1f)
        ty = y.coerceIn(0f, scrH - 1f)
        if (shz) {
            if (!held) return
            if (holdMode) {
                val now = SystemClock.uptimeMillis()
                val wait = 8L - (now - lastMoveSent)
                if (wait <= 0L) {
                    handler.removeCallbacks(shzMoveRunnable)
                    shzMovePending = false
                    lastMoveSent = now
                    lastDispatchAt = now
                    ShizukuLink.touch(MotionEvent.ACTION_MOVE, tx, ty, shzId())
                } else if (!shzMovePending) {
                    shzMovePending = true
                    handler.postDelayed(shzMoveRunnable, wait)
                }
            } else {
                ShizukuLink.setTarget(tx, ty)
            }
            return
        }
        if (holdMode && held && !busy) holdNext()
    }

    private fun up() {
        held = false
        handler.removeCallbacks(burstRunnable)
        if (shz) {
            releaseShz()
            return
        }
        if (holdMode) {
            ending = true
            if (!busy) holdNext()
        }
    }

    // ===== Modo TOQUES SEGUIDOS =====
    // Una ráfaga: varios toques con 10 milisegundos entre uno y otro. La siguiente se programa con reloj justo
    // cuando termina el último toque de esta, para que no haya pausa entre ráfagas mientras el verde siga presionado.
    // Si el sistema cancela una ráfaga, se manda otra enseguida.
    private fun burst() {
        if (!held) return
        val b = GestureDescription.Builder()
        val n = maxOf(1, minOf(burstClicks, GestureDescription.getMaxStrokeCount()))
        for (i in 0 until n) {
            val path = Path()
            path.moveTo(tx, ty)
            b.addStroke(StrokeDescription(path, i * 1000L / clicksPerSecond, tapMs, false))
        }
        val id = ++burstId
        lastDispatchAt = SystemClock.uptimeMillis()
        val ok = dispatchGesture(b.build(),
            object : GestureResultCallback() {
                override fun onCancelled(g: GestureDescription?) {
                    if (id != burstId || !held) return
                    cancels++
                    if (cancels <= 3 || cancels % 50 == 0) note("toques: ráfaga " + id + " cancelada por el sistema (" + cancels + "), se repite")
                    handler.removeCallbacks(burstRunnable)
                    handler.postDelayed(burstRunnable, 5L)
                }
            }, null)
        sentCount++
        if (sentCount <= 2) note("toques: ráfaga " + id + " enviada, aceptada=" + ok)
        handler.postDelayed(burstRunnable, (n - 1) * 1000L / clicksPerSecond + tapMs + 2L)
    }

    // ===== Modo MANTENER PRESIONADO =====
    // Un solo dedo virtual que se queda apretado en el rojo. Se encadenan tramos sin soltar: si la bolita se movió,
    // el dedo avanza hasta ahí, y si no, se queda en el mismo punto. Si el sistema lo corta, se vuelve a poner.
    private fun holdStart() {
        stroke = StrokeDescription(Path().apply { moveTo(lx, ly) }, 0, dur, true)
        holdSend(false)
    }

    private fun holdNext() {
        val s = stroke ?: return
        if (ending) {
            stroke = s.continueStroke(Path().apply { moveTo(lx, ly) }, 0, dur, false)
            holdSend(true)
            return
        }
        val p = Path()
        p.moveTo(lx, ly)
        if (tx != lx || ty != ly) {
            p.lineTo(tx, ty)
            lx = tx
            ly = ty
        }
        stroke = s.continueStroke(p, 0, dur, true)
        holdSend(false)
    }

    private fun holdSend(isLast: Boolean) {
        val s = stroke ?: return
        val my = gen
        busy = true
        lastDispatchAt = SystemClock.uptimeMillis()
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(s).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    if (my != gen) return
                    busy = false
                    if (isLast) stroke = null else holdNext()
                }
                override fun onCancelled(g: GestureDescription?) {
                    if (my != gen) return
                    busy = false
                    stroke = null
                    cancels++
                    if (cancels <= 3 || cancels % 50 == 0) note("mantener: tramo cancelado por el sistema (" + cancels + ")")
                    if (held) {
                        handler.postDelayed({
                            if (my == gen && held && stroke == null) holdStart()
                        }, 15L)
                    }
                }
            }, null)
        if (!ok) {
            busy = false
            stroke = null
            note("mantener: tramo rechazado")
        }
    }

    // Suelta el dedo virtual de Shizuku (al soltar, al girar la pantalla o al entrar a editar)
    private fun releaseShz() {
        if (!shz) return
        shz = false
        handler.removeCallbacks(pingRunnable)
        handler.removeCallbacks(shzMoveRunnable)
        shzMovePending = false
        if (holdMode) {
            ShizukuLink.touch(MotionEvent.ACTION_UP, tx, ty, shzId())
        } else {
            ShizukuLink.taps(false, tx, ty, 10, shzId())
        }
        // Las primeras veces, anota cuantos eventos mando el servicio y si hubo errores
        if (shzInfoCount < 8) {
            shzInfoCount++
            handler.postDelayed({
                val i = try {
                    ShizukuLink.service?.info()
                } catch (t: Throwable) {
                    null
                }
                if (i != null) note("shizuku estado: " + i)
            }, 150L)
        }
    }

    // Suelta el dedo virtual de inmediato (al girar la pantalla o al entrar a editar)
    private fun releaseNow() {
        val s = stroke ?: return
        try {
            val end = s.continueStroke(Path().apply { moveTo(lx, ly) }, 0, dur, false)
            dispatchGesture(GestureDescription.Builder().addStroke(end).build(), null, null)
        } catch (_: Exception) {}
        stroke = null
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() {
        instance = null
        releaseShz()
        handler.removeCallbacksAndMessages(null)
        if (::wm.isInitialized) {
            lensRemove()
            clearViews()
        }
        super.onDestroy()
    }
}
