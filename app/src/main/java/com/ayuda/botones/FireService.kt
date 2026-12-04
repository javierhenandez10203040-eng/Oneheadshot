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

    // ===== AJUSTES: cambia estos números =====
    private val slaveXfrac = 0.85f
    private val slaveYfrac = 0.65f
    private val slaveSizeDp = 70
    private val masterXfrac = 0.40f
    private val masterYfrac = 0.55f
    private val masterSizeDp = 200
    private val reachDp = 60
    private val dur = 40L
    // =========================================

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val views = mutableListOf<View>()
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

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private class Circle(c: Context, col: Int) : View(c) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col }
        override fun onDraw(cv: Canvas) {
            cv.drawCircle(width / 2f, height / 2f, minOf(width, height) / 2f - 2f, p)
        }
    }

    // Tamaño real de la pantalla en este momento (cambia al girar el celular)
    @Suppress("DEPRECATION")
    private fun screen(): Pair<Int, Int> {
        val m = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(m)
        return Pair(m.widthPixels, m.heightPixels)
    }

    private fun add(v: View, size: Int, x: Int, y: Int, touch: Boolean) {
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!touch) f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val lp = WindowManager.LayoutParams(size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, f, PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = x
        lp.y = y
        wm.addView(v, lp)
        views.add(v)
    }

    private fun clearViews() {
        views.forEach { try { wm.removeView(it) } catch (_: Exception) {} }
        views.clear()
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
        val ss = dp(slaveSizeDp)
        val ms = dp(masterSizeDp)
        reach = dp(reachDp).toFloat()
        sx = w * slaveXfrac
        sy = h * slaveYfrac

        val slave = Circle(this, Color.argb(110, 255, 0, 0))
        add(slave, ss, (sx - ss / 2).toInt(), (sy - ss / 2).toInt(), false)

        val master = Circle(this, Color.argb(90, 0, 200, 0))
        master.setOnTouchListener { _, e ->
            val r = ms / 2f
            var dx = (e.x - r) / r
            var dy = (e.y - r) / r
            val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (len > 1f) { dx /= len; dy /= len }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> down()
                MotionEvent.ACTION_MOVE -> move(sx + dx * reach, sy + dy * reach)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> up()
            }
            true
        }
        add(master, ms, (w * masterXfrac - ms / 2).toInt(), (h * masterYfrac - ms / 2).toInt(), true)
    }

    override fun onServiceConnected() {
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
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

    private fun down() {
        gen++
        busy = false
        lx = sx
        ly = sy
        ending = false
        pend = null
        stroke = StrokeDescription(Path().apply { moveTo(lx, ly) }, 0, dur, true)
        send(false)
    }

    private fun move(x: Float, y: Float) {
        pend = PointF(x, y)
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
        handler.removeCallbacksAndMessages(null)
        if (::wm.isInitialized) clearViews()
        super.onDestroy()
    }
}
