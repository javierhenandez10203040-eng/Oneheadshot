package com.ayuda.botones

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.content.Context
import android.content.res.Configuration
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.*
import android.view.accessibility.AccessibilityEvent

class FireService : AccessibilityService() {

    companion object {
        var instance: FireService? = null
    }

    // ===== AJUSTES (las posiciones y tamaños se cambian con el botón EDIT en pantalla) =====
    private val reachDp = 60     // qué tanto se mueve el dedo virtual alrededor del círculo rojo
    private val dur = 40L
    // ========================================================================================

    // Elementos: 0 = rojo (disparo), 1 = verde (joystick), 2 = botón EDIT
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

    private var sx = 0f
    private var sy = 0f
    private var reach = 0f
    private var stroke: StrokeDescription? = null
    private var busy = false
    private var pend: PointF? = null
    private var ending = false
    private var lx = 0f
    private var ly = 0f
    // Contador: cada toque nuevo invalida los avisos de gestos anteriores
    private var gen = 0

    // Estado del arrastre en modo edición
    private var dragMode = 0
    private var sRawX = 0f
    private var sRawY = 0f
    private var sX = 0
    private var sY = 0
    private var sCx = 0f
    private var sCy = 0f
    private var sSize = 0
    private var sDist = 1f

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private class Pad(c: Context, fc: Int) : View(c) {
        private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fc }
        private val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(170, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val knobP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(210, 255, 255, 255) }
        private val txtP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
        }
        var label = ""
        var showKnob = false
        var edit = false
        var kx = 0f
        var ky = 0f

        override fun onDraw(cv: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f - 3f
            cv.drawCircle(cx, cy, r, fillP)
            cv.drawCircle(cx, cy, r, ringP)
            if (showKnob && !edit) {
                val kr = r * 0.35f
                cv.drawCircle(cx + kx * (r - kr), cy + ky * (r - kr), kr, knobP)
            }
            if (edit) cv.drawCircle(cx, cy, r * 0.65f, ringP)
            if (label.isNotEmpty()) {
                txtP.textSize = r * 0.35f
                cv.drawText(label, cx, cy + txtP.textSize / 3f, txtP)
            }
        }
    }

    // Tamaño real de la pantalla en este momento (cambia al girar el celular)
    @Suppress("DEPRECATION")
    private fun screen(): Pair<Int, Int> {
        val m = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(m)
        return Pair(m.widthPixels, m.heightPixels)
    }

    private fun addPad(v: Pad, size: Int, x: Int, y: Int, touch: Boolean) {
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!touch) f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val lp = WindowManager.LayoutParams(size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, f, PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = x
        lp.y = y
        wm.addView(v, lp)
        pads.add(v)
        lps.add(lp)
    }

    private fun clearViews() {
        pads.forEach { try { wm.removeView(it) } catch (_: Exception) {} }
        pads.clear()
        lps.clear()
    }

    private fun resetTouch() {
        gen++
        busy = false
        stroke = null
        pend = null
        ending = false
    }

    private fun buildViews() {
        clearViews()
        val (w, h) = screen()
        scrW = w
        scrH = h
        pre = if (w > h) "L" else "P"
        reach = dp(reachDp).toFloat()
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
            pad.showKnob = (i == masterIdx)
            pad.label = if (i == gearIdx) "EDIT" else ""
            pad.setOnTouchListener { _, e -> onPadTouch(i, e); true }
            addPad(pad, size, (w * fx - size / 2f).toInt(), (h * fy - size / 2f).toInt(), i != slaveIdx)
        }
        editing = false
    }

    override fun onServiceConnected() {
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        instance = this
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
            prefs.edit().clear().apply()
            resetTouch()
            buildViews()
        }
    }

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
        val pad = pads[masterIdx]
        val r = pad.width / 2f
        var dx = (e.x - r) / r
        var dy = (e.y - r) / r
        val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len > 1f) {
            dx /= len
            dy /= len
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pad.kx = dx
                pad.ky = dy
                pad.invalidate()
                down()
            }
            MotionEvent.ACTION_MOVE -> {
                pad.kx = dx
                pad.ky = dy
                pad.invalidate()
                move(sx + dx * reach, sy + dy * reach)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pad.kx = 0f
                pad.ky = 0f
                pad.invalidate()
                up()
            }
        }
    }

    // Modo edición: arrastra desde el centro para mover, desde el borde para cambiar el tamaño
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
            pad.kx = 0f
            pad.ky = 0f
            pad.label = when {
                i == gearIdx -> if (on) "OK" else "EDIT"
                on && i == slaveIdx -> "DISPARO"
                on -> "JOYSTICK"
                else -> ""
            }
            pad.invalidate()
            try { wm.updateViewLayout(pad, lp) } catch (_: Exception) {}
        }
    }

    private fun editTouch(i: Int, e: MotionEvent) {
        val lp = lps[i]
        val pad = pads[i]
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sSize = lp.width
                sCx = lp.x + sSize / 2f
                sCy = lp.y + sSize / 2f
                sDist = Math.hypot((e.rawX - sCx).toDouble(), (e.rawY - sCy).toDouble()).toFloat()
                dragMode = if (sDist > sSize / 2f * 0.65f) 2 else 1
                if (sDist < 1f) sDist = 1f
                sRawX = e.rawX
                sRawY = e.rawY
                sX = lp.x
                sY = lp.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragMode == 1) {
                    val half = lp.width / 2
                    lp.x = (sX + (e.rawX - sRawX)).toInt().coerceIn(-half, scrW - half)
                    lp.y = (sY + (e.rawY - sRawY)).toInt().coerceIn(-half, scrH - half)
                } else if (dragMode == 2) {
                    val d = Math.hypot((e.rawX - sCx).toDouble(), (e.rawY - sCy).toDouble()).toFloat()
                    var ns = (sSize * d / sDist).toInt()
                    ns = ns.coerceIn(dp(30), minOf(scrW, scrH))
                    lp.width = ns
                    lp.height = ns
                    lp.x = (sCx - ns / 2f).toInt()
                    lp.y = (sCy - ns / 2f).toInt()
                }
                try { wm.updateViewLayout(pad, lp) } catch (_: Exception) {}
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

    private fun down() {
        gen++
        busy = false
        val s = lps[slaveIdx]
        sx = (s.x + s.width / 2f).coerceIn(0f, scrW - 1f)
        sy = (s.y + s.height / 2f).coerceIn(0f, scrH - 1f)
        lx = sx
        ly = sy
        ending = false
        pend = null
        stroke = StrokeDescription(Path().apply { moveTo(lx, ly) }, 0, dur, true)
        send(false)
    }

    private fun move(x: Float, y: Float) {
        pend = PointF(x.coerceIn(0f, scrW - 1f), y.coerceIn(0f, scrH - 1f))
        if (!busy) next()
    }

    private fun up() {
        ending = true
        if (!busy) next()
    }

    private fun next() {
        val s = stroke ?: return
        if (ending) {
            stroke = s.continueStroke(Path().apply { moveTo(lx, ly) }, 0, dur, false)
            send(true)
            return
        }
        val t = pend ?: return
        pend = null
        val p = Path().apply { moveTo(lx, ly); lineTo(t.x, t.y) }
        lx = t.x
        ly = t.y
        stroke = s.continueStroke(p, 0, dur, true)
        send(false)
    }

    private fun send(isLast: Boolean) {
        val s = stroke ?: return
        val my = gen
        busy = true
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(s).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    if (my != gen) return
                    busy = false
                    if (isLast) stroke = null else next()
                }
                override fun onCancelled(g: GestureDescription?) {
                    if (my != gen) return
                    busy = false
                    stroke = null
                    pend = null
                }
            }, null)
        if (!ok) {
            busy = false
            stroke = null
            pend = null
        }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() {
        instance = null
        handler.removeCallbacksAndMessages(null)
        if (::wm.isInitialized) clearViews()
        super.onDestroy()
    }
}
