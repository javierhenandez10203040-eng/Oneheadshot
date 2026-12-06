package com.ayuda.botones

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.content.Context
import android.content.res.Configuration
import android.graphics.*
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.*
import android.view.accessibility.AccessibilityEvent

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
    private val upSensitivity = 3.0f    // sensibilidad de la bolita blanca (mayor = llega al máximo con menos recorrido)
    private val wedgeDeg = 75f          // la bolita solo se mueve hacia arriba y hasta 75° a cada lado de la vertical
    private val deadZone = 0.12f        // temblor del dedo que se ignora (12% del radio del verde)
    // ========================================================================================

    // Elementos: 0 = rojo (disparo), 1 = verde (joystick con bolita), 2 = botón EDIT
    private val defFx = floatArrayOf(0.85f, 0.40f, 0.06f)
    private val defFy = floatArrayOf(0.65f, 0.55f, 0.14f)
    private val defSz = intArrayOf(70, 200, 46)
    private val slaveIdx = 0
    private val masterIdx = 1
    private val gearIdx = 2

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }
    private val pads = ArrayList<Pad>()
    private val lps = ArrayList<WindowManager.LayoutParams>()
    private var scrW = 0
    private var scrH = 0
    private var pre = "P"
    private var editing = false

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
            ShizukuLink.touch(MotionEvent.ACTION_MOVE, tx, ty, devIds[shzDev])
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
    private var repeatIdx = 0
    private var repeatDelta = 0
    private val repeater = object : Runnable {
        override fun run() {
            resizePad(repeatIdx, repeatDelta)
            handler.postDelayed(this, 110)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private class Pad(c: Context, fc: Int) : View(c) {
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
        var label = ""
        var showBall = false
        var edit = false
        var active = false
        var ox = 0f
        var oy = 0f

        override fun onDraw(cv: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f - 3f
            fillP.alpha = if (active) minOf(255, baseA + 100) else baseA
            cv.drawCircle(cx, cy, r, fillP)
            cv.drawCircle(cx, cy, r, ringP)
            if (showBall && !edit) {
                // La bolita blanca descansa en la parte de arriba y se mueve hacia arriba y hacia los lados de arriba
                cv.drawCircle(cx + ox * r * 0.3f, cy - r * 0.5f + oy * r * 0.3f, r * 0.2f, ballP)
            }
            if (label.isNotEmpty()) {
                txtP.textSize = r * 0.35f
                cv.drawText(label, cx, cy + txtP.textSize / 3f, txtP)
            }
        }
    }

    // Botón redondo con signo menos o más (se dibuja con líneas, no con texto)
    private class Btn(c: Context, private val plus: Boolean) : View(c) {
        private val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(230, 30, 30, 30) }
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

    // Tamaño real de la pantalla en este momento (cambia al girar el celular)
    @Suppress("DEPRECATION")
    private fun screen(): Pair<Int, Int> {
        val m = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(m)
        return Pair(m.widthPixels, m.heightPixels)
    }

    private fun newParams(w: Int, h: Int, touch: Boolean): WindowManager.LayoutParams {
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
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

    private fun addPad(v: Pad, size: Int, x: Int, y: Int, touch: Boolean) {
        val lp = newParams(size, size, touch)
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
        val fills = intArrayOf(
            Color.argb(110, 255, 0, 0),
            Color.argb(90, 0, 200, 0),
            Color.argb(120, 70, 70, 70)
        )
        for (i in 0..2) {
            val fx = prefs.getFloat(pre + i + "x", defFx[i])
            val fy = prefs.getFloat(pre + i + "y", defFy[i])
            val size = dp(prefs.getInt(pre + i + "s", defSz[i]))
            val pad = Pad(this, fills[i])
            pad.showBall = (i == masterIdx)
            pad.label = if (i == gearIdx) "EDIT" else ""
            pad.setOnTouchListener { _, e -> onPadTouch(i, e); true }
            addPad(pad, size, (w * fx - size / 2f).toInt(), (h * fy - size / 2f).toInt(), i != slaveIdx)
        }
        editing = false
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

    // Lo llama el botón "Restablecer" de la app
    fun resetLayout() {
        handler.post {
            val savedMode = prefs.getInt("mode", 0)
            prefs.edit().clear().putInt("mode", savedMode).apply()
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
                    if (shz) {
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

    // Convierte el movimiento del dedo en la salida de la bolita: solo hacia arriba y hacia los lados de arriba
    private fun steer(e: MotionEvent) {
        if (pads.size < 3) return
        val r = pads[masterIdx].width / 2f
        val nx = (e.rawX - gcx) / r
        val ny = minOf((e.rawY - gcy) / r, 0f)   // lo que va hacia abajo se ignora
        val raw = Math.hypot(nx.toDouble(), ny.toDouble()).toFloat()
        var ox = 0f
        var oy = 0f
        if (raw >= deadZone) {
            var phi = Math.atan2(Math.abs(nx).toDouble(), (-ny).toDouble())   // 0 = justo hacia arriba
            val maxPhi = Math.toRadians(wedgeDeg.toDouble())
            if (phi > maxPhi) phi = maxPhi
            val mag = minOf(raw * upSensitivity, 1f)
            val sgn = if (nx < 0f) -1f else 1f
            ox = sgn * Math.sin(phi).toFloat() * mag
            oy = -Math.cos(phi).toFloat() * mag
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

    // ===== Modo edición: arrastra un círculo para moverlo; el tamaño se cambia con sus botones - y + =====
    private fun setEdit(on: Boolean) {
        if (pads.size < 3) return
        resetTouch()
        editing = on
        for (i in 0..2) {
            val lp = lps[i]
            var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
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
            pad.invalidate()
            try { wm.updateViewLayout(pad, lp) } catch (_: Exception) {}
        }
        if (on) addCtrls() else removeCtrls()
    }

    private fun addCtrls() {
        removeCtrls()
        val b = dp(40)
        for (i in 0..2) {
            for (k in 0..1) {
                val v = Btn(this, k == 1)
                val delta = if (k == 1) 1 else -1
                v.setOnTouchListener { _, e -> onCtrlTouch(i, delta, e); true }
                val lp = newParams(b, b, true)
                wm.addView(v, lp)
                ctrls.add(v)
                ctrlLps.add(lp)
            }
        }
        for (i in 0..2) placeCtrls(i)
    }

    private fun removeCtrls() {
        handler.removeCallbacks(repeater)
        ctrls.forEach { try { wm.removeView(it) } catch (_: Exception) {} }
        ctrls.clear()
        ctrlLps.clear()
    }

    // Pone los dos botones (menos y más) debajo del círculo, o arriba si no hay espacio
    private fun placeCtrls(i: Int) {
        if (ctrls.size < 6 || i >= lps.size) return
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
    }

    // Cambia el tamaño del círculo i sin mover su centro (pasos de 10 dp, o de 4 dp si ya es chico)
    private fun resizePad(i: Int, delta: Int) {
        if (i >= lps.size || i >= pads.size) return
        val lp = lps[i]
        val cx = lp.x + lp.width / 2f
        val cy = lp.y + lp.height / 2f
        val step = if (lp.width <= dp(40)) dp(4) else dp(10)
        val minSize = if (i == slaveIdx) dp(10) else dp(30)
        val ns = (lp.width + delta * step).coerceIn(minSize, minOf(scrW, scrH))
        lp.width = ns
        lp.height = ns
        lp.x = (cx - ns / 2f).toInt()
        lp.y = (cy - ns / 2f).toInt()
        try { wm.updateViewLayout(pads[i], lp) } catch (_: Exception) {}
        placeCtrls(i)
    }

    private fun onCtrlTouch(i: Int, delta: Int, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                repeatIdx = i
                repeatDelta = delta
                resizePad(i, delta)
                handler.removeCallbacks(repeater)
                handler.postDelayed(repeater, 400)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(repeater)
                if (i < lps.size) savePad(i)
            }
        }
    }

    private fun editTouch(i: Int, e: MotionEvent) {
        val lp = lps[i]
        val pad = pads[i]
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sRawX = e.rawX
                sRawY = e.rawY
                sX = lp.x
                sY = lp.y
            }
            MotionEvent.ACTION_MOVE -> {
                val half = lp.width / 2
                lp.x = (sX + (e.rawX - sRawX)).toInt().coerceIn(-half, scrW - half)
                lp.y = (sY + (e.rawY - sRawY)).toInt().coerceIn(-half, scrH - half)
                try { wm.updateViewLayout(pad, lp) } catch (_: Exception) {}
                placeCtrls(i)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val moved = Math.hypot((e.rawX - sRawX).toDouble(), (e.rawY - sRawY).toDouble())
                if (i == gearIdx && moved < dp(8)) {
                    setEdit(false)
                    return
                }
                savePad(i)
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
            .putInt(pre + i + "s", Math.round(lp.width / d))
            .apply()
    }

    // ===== Dedo virtual =====
    private fun down() {
        gen++
        holdMode = prefs.getInt("mode", 0) == 1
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
        shz = engine == 1 && ShizukuLink.ready()
        if (engine == 1 && !shz) {
            ShizukuLink.tryBind(this)
            note("shizuku: todavía no está listo, en este toque uso accesibilidad")
        }
        note("verde DOWN modo=" + (if (holdMode) "mantener" else "toques") +
            (if (shz) " [shizuku, identidad " + devIds[shzDev] + "]" else "") +
            " en " + sx.toInt() + "," + sy.toInt())
        if (shz) {
            lastDispatchAt = SystemClock.uptimeMillis()
            if (holdMode) ShizukuLink.touch(MotionEvent.ACTION_DOWN, sx, sy, devIds[shzDev])
            else ShizukuLink.taps(true, sx, sy, 1000 / clicksPerSecond, devIds[shzDev])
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
                    ShizukuLink.touch(MotionEvent.ACTION_MOVE, tx, ty, devIds[shzDev])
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
            ShizukuLink.touch(MotionEvent.ACTION_UP, tx, ty, devIds[shzDev])
        } else {
            ShizukuLink.taps(false, tx, ty, 10, devIds[shzDev])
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
        if (::wm.isInitialized) clearViews()
        super.onDestroy()
    }
}
