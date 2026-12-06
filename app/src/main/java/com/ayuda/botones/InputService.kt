package com.ayuda.botones

import android.os.IBinder
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.lang.reflect.Method

// Esta clase corre DENTRO del proceso que Shizuku arranca con permisos de ADB (no dentro de la app).
// Aquí se mandan los toques como lo haría "adb shell input", pero con un dedo que se queda presionado.
class InputService : IInputService.Stub() {

    private var target: Any? = null
    private var injectM: Method? = null
    private var injectArgs = 2
    private var displayM: Method? = null
    private var how = "sin iniciar"

    private val lock = Any()
    private var holdDown = false
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var lastDev = 0
    private var sent = 0
    private var fails = 0
    private var lastErr = ""

    @Volatile private var lastPing = 0L
    @Volatile private var tapRun = false
    @Volatile private var tapX = 0f
    @Volatile private var tapY = 0f

    init {
        setup()
        startWatchdog()
    }

    private fun describe(t: Throwable): String {
        val c = t.cause ?: t
        return c.javaClass.simpleName + ": " + c.message
    }

    // Busca el método que inyecta eventos de entrada (cambia un poco entre versiones de Android)
    private fun pick(inst: Any?, c: Class<*>): Boolean {
        if (inst == null) return false
        val ie = InputEvent::class.java
        val ip = Int::class.javaPrimitiveType
        try {
            injectM = c.getMethod("injectInputEvent", ie, ip)
            injectArgs = 2
            target = inst
            return true
        } catch (_: Throwable) {
        }
        try {
            injectM = c.getMethod("injectInputEvent", ie, ip, ip)
            injectArgs = 3
            target = inst
            return true
        } catch (_: Throwable) {
        }
        try {
            injectM = c.getMethod("injectInputEventToTarget", ie, ip, ip)
            injectArgs = 3
            target = inst
            return true
        } catch (_: Throwable) {
        }
        return false
    }

    private fun setup() {
        try {
            displayM = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
        } catch (_: Throwable) {
            displayM = null
        }
        val tries = ArrayList<String>()
        // Camino 1: el servicio "input" directo (no necesita contexto de app)
        try {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "input") as IBinder
            val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
            val iim = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            if (iim != null && pick(iim, iim.javaClass)) {
                how = "IInputManager"
                return
            }
            tries.add("IInputManager sin metodo")
        } catch (t: Throwable) {
            tries.add("IInputManager: " + describe(t))
        }
        // Camino 2: InputManagerGlobal (Android 14 en adelante)
        try {
            val c = Class.forName("android.hardware.input.InputManagerGlobal")
            val inst = c.getDeclaredMethod("getInstance").invoke(null)
            if (pick(inst, c)) {
                how = "InputManagerGlobal"
                return
            }
            tries.add("InputManagerGlobal sin metodo")
        } catch (t: Throwable) {
            tries.add("InputManagerGlobal: " + describe(t))
        }
        // Camino 3: InputManager (lo que usa la herramienta "input" del sistema)
        try {
            val c = Class.forName("android.hardware.input.InputManager")
            val inst = c.getDeclaredMethod("getInstance").invoke(null)
            if (pick(inst, c)) {
                how = "InputManager"
                return
            }
            tries.add("InputManager sin metodo")
        } catch (t: Throwable) {
            tries.add("InputManager: " + describe(t))
        }
        how = "FALLO (" + tries.joinToString("; ") + ")"
    }

    private fun event(action: Int, x: Float, y: Float, dev: Int): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties())
        props[0].id = 0
        props[0].toolType = MotionEvent.TOOL_TYPE_FINGER
        val coords = arrayOf(MotionEvent.PointerCoords())
        coords[0].x = x
        coords[0].y = y
        coords[0].pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
        coords[0].size = 1f
        val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, props, coords,
            0, 0, 1f, 1f, dev, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try {
            displayM?.invoke(e, 0)
        } catch (_: Throwable) {
        }
        return e
    }

    // Manda el evento sin esperar respuesta (modo asincrono = 0)
    private fun inject(e: MotionEvent): Boolean {
        val m = injectM ?: return false
        return try {
            val r = if (injectArgs == 3) m.invoke(target, e, 0, -1) else m.invoke(target, e, 0)
            sent++
            if (r is Boolean) r else true
        } catch (t: Throwable) {
            fails++
            lastErr = describe(t)
            false
        }
    }

    private fun sendLocked(action: Int, x: Float, y: Float, dev: Int) {
        lastX = x
        lastY = y
        lastDev = dev
        val e = event(action, x, y, dev)
        inject(e)
        e.recycle()
    }

    private fun sleepUntil(t: Long) {
        val d = t - SystemClock.uptimeMillis()
        if (d > 0) {
            try {
                Thread.sleep(d)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun touchLocked(action: Int, x: Float, y: Float, dev: Int) {
        if (action == MotionEvent.ACTION_DOWN) {
            if (holdDown) sendLocked(MotionEvent.ACTION_UP, lastX, lastY, lastDev)
            downTime = SystemClock.uptimeMillis()
            holdDown = true
            sendLocked(MotionEvent.ACTION_DOWN, x, y, dev)
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (holdDown) sendLocked(MotionEvent.ACTION_MOVE, x, y, dev)
        } else if (action == MotionEvent.ACTION_UP) {
            if (holdDown) {
                holdDown = false
                sendLocked(MotionEvent.ACTION_UP, x, y, dev)
            }
        }
    }

    private fun releaseHoldLocked() {
        if (holdDown) {
            holdDown = false
            sendLocked(MotionEvent.ACTION_UP, lastX, lastY, lastDev)
        }
    }

    // Si la app deja de avisar (se cerró o se trabó), se suelta todo para que no quede un dedo pegado
    private fun startWatchdog() {
        val t = Thread {
            while (true) {
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                }
                if (SystemClock.uptimeMillis() - lastPing > 1500L) {
                    if (tapRun) tapRun = false
                    synchronized(lock) {
                        releaseHoldLocked()
                    }
                }
            }
        }
        t.isDaemon = true
        t.start()
    }

    override fun touch(action: Int, x: Float, y: Float, deviceId: Int) {
        lastPing = SystemClock.uptimeMillis()
        synchronized(lock) {
            touchLocked(action, x, y, deviceId)
        }
    }

    override fun taps(on: Boolean, x: Float, y: Float, periodMs: Int, deviceId: Int) {
        lastPing = SystemClock.uptimeMillis()
        tapX = x
        tapY = y
        if (!on) {
            tapRun = false
            return
        }
        if (tapRun) return
        tapRun = true
        val period = maxOf(4, periodMs).toLong()
        val t = Thread {
            var next = SystemClock.uptimeMillis()
            while (tapRun) {
                val px = tapX
                val py = tapY
                val t0 = SystemClock.uptimeMillis()
                synchronized(lock) {
                    downTime = t0
                    sendLocked(MotionEvent.ACTION_DOWN, px, py, deviceId)
                }
                sleepUntil(t0 + 4L)
                synchronized(lock) {
                    sendLocked(MotionEvent.ACTION_UP, px, py, deviceId)
                }
                next += period
                val now = SystemClock.uptimeMillis()
                if (next < now) next = now
                sleepUntil(next)
            }
        }
        t.isDaemon = true
        t.start()
    }

    override fun setTarget(x: Float, y: Float) {
        lastPing = SystemClock.uptimeMillis()
        tapX = x
        tapY = y
    }

    override fun ping() {
        lastPing = SystemClock.uptimeMillis()
    }

    override fun info(): String {
        return "uid " + android.os.Process.myUid() + ", via " + how + ", enviados " + sent + ", fallos " + fails +
            (if (lastErr.isEmpty()) "" else ", ultimo error " + lastErr)
    }

    override fun destroy() {
        tapRun = false
        synchronized(lock) {
            releaseHoldLocked()
        }
        System.exit(0)
    }

    override fun exit() {
        destroy()
    }
}
