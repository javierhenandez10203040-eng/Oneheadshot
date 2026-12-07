package com.ayuda.botones

import android.os.IBinder
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.io.FileOutputStream
import java.lang.reflect.Method

private const val EV_DEV = -2   // identidad especial: toque nativo (evdev)
private const val EV_SYN = 0
private const val EV_ABS = 3
private const val A_SLOT = 0x2f
private const val A_MAJOR = 0x30
private const val A_X = 0x35
private const val A_Y = 0x36
private const val A_TRACK = 0x39
private const val A_PRESS = 0x3a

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

    // Motor nativo (evdev); estos campos van antes del bloque init para que no se reinicien
    private val evSize = if (android.os.Process.is64Bit()) 24 else 16
    private var evOut: FileOutputStream? = null
    private var evErr = "sin iniciar"
    private var evInfo = "evdev sin iniciar"
    private var evDev: EvDev? = null
    private var evSlot = 0
    private var evTid = 0
    private var evIsDown = false
    private var evRot = 0
    private var evW = 1080
    private var evH = 2400
    private var evSent = 0
    private var evLastRx = 0
    private var evLastRy = 0
    private var evFails = 0
    private var evLastErr = ""
    private val evLines = ArrayList<String>()

    init {
        setup()
        try {
            evSetup()
        } catch (t: Throwable) {
            evInfo = "evdev FALLO (" + describe(t) + ")"
            evLines.add("evdev: error al iniciar: " + describe(t))
        }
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

    // ===== Motor nativo (evdev) =====
    // El dedo virtual se escribe directo en el dispositivo táctil del teléfono, como si fuera otro dedo de la pantalla.
    // Así el sistema ve un solo dispositivo con varios dedos y no corta tu dedo real (lo hace cuando el toque
    // viene de otro dispositivo, como pasa con la accesibilidad o con "input").
    private class EvDev {
        var path = ""
        var name = ""
        var hasX = false
        var hasY = false
        var slotMax = -1
        var minX = 0
        var maxX = 0
        var minY = 0
        var maxY = 0
        var trMax = 65535
        var major = 0
        var press = 0
        var direct = false
    }

    // Busca la pantalla táctil con "getevent" y abre su archivo para escribir
    private fun evSetup() {
        val devs = ArrayList<EvDev>()
        try {
            val p = ProcessBuilder("/system/bin/getevent", "-pl").redirectErrorStream(true).start()
            val lines = ArrayList<String>()
            val th = Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { lines.add(it) }
                } catch (_: Throwable) {
                }
            }
            th.start()
            th.join(4000)
            if (th.isAlive) {
                p.destroy()
                evErr = "getevent no respondió"
                evInfo = "evdev FALLO (" + evErr + ")"
                evLines.add("evdev: " + evErr)
                return
            }
            val re = Regex("(ABS_[A-Z_0-9]+)\\s*:\\s*value\\s+(-?\\d+),\\s*min\\s+(-?\\d+),\\s*max\\s+(-?\\d+)")
            var cur: EvDev? = null
            for (ln in lines) {
                if (ln.startsWith("add device")) {
                    val nd = EvDev()
                    nd.path = ln.substringAfter(": ").trim()
                    devs.add(nd)
                    cur = nd
                    continue
                }
                val d = cur ?: continue
                if (ln.contains("name:")) {
                    d.name = ln.substringAfter('"').substringBeforeLast('"')
                    continue
                }
                if (ln.contains("INPUT_PROP_DIRECT")) d.direct = true
                val m = re.find(ln) ?: continue
                val mn = m.groupValues[3].toInt()
                val mx = m.groupValues[4].toInt()
                when (m.groupValues[1]) {
                    "ABS_MT_SLOT" -> d.slotMax = mx
                    "ABS_MT_POSITION_X" -> {
                        d.hasX = true
                        d.minX = mn
                        d.maxX = mx
                    }
                    "ABS_MT_POSITION_Y" -> {
                        d.hasY = true
                        d.minY = mn
                        d.maxY = mx
                    }
                    "ABS_MT_TRACKING_ID" -> d.trMax = mx
                    "ABS_MT_TOUCH_MAJOR" -> d.major = mx
                    "ABS_MT_PRESSURE" -> d.press = mx
                    else -> {}
                }
            }
        } catch (t: Throwable) {
            evErr = "getevent: " + describe(t)
            evInfo = "evdev FALLO (" + evErr + ")"
            evLines.add("evdev: " + evErr)
            return
        }
        val cands = devs.filter { it.hasX && it.hasY && it.slotMax >= 1 }
        val pick = cands.firstOrNull { it.direct } ?: cands.maxByOrNull { it.maxX }
        evLines.add("evdev: dispositivos de entrada vistos: " + devs.size + ", pantallas multitoque: " + cands.size +
            ", /dev/uinput escribible: " + (if (java.io.File("/dev/uinput").canWrite()) "si" else "no"))
        if (pick == null) {
            evErr = "no encontré la pantalla táctil entre los dispositivos"
            evInfo = "evdev FALLO (" + evErr + ")"
            evLines.add("evdev: " + evErr)
            return
        }
        evDev = pick
        evSlot = minOf(pick.slotMax, 9)
        val desc = pick.path + " \"" + pick.name + "\" x " + pick.minX + ".." + pick.maxX + " y " + pick.minY + ".." + pick.maxY +
            " huecos 0.." + pick.slotMax + " id max " + pick.trMax + " mayor " + pick.major + " presion " + pick.press
        try {
            evOut = FileOutputStream(pick.path)
            evErr = ""
            evInfo = "evdev OK"
            evLines.add("evdev: puedo escribir en " + desc)
            // Por si quedó un dedo virtual pegado de una vez anterior
            evWrite(evUpFrame())
        } catch (t: Throwable) {
            evErr = "no puedo escribir en " + pick.path + ": " + describe(t)
            evInfo = "evdev FALLO (" + evErr + ")"
            evLines.add("evdev: " + evErr + " [" + desc + "]")
        }
    }

    // Escribe varios eventos de una vez (tipo, código, valor, tipo, código, valor...) en el dispositivo táctil
    private fun evWrite(ev: IntArray): Boolean {
        val out = evOut ?: return false
        val n = ev.size / 3
        if (n == 0) return false
        val b = java.nio.ByteBuffer.allocate(n * evSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) {
            if (evSize == 24) {
                b.putLong(0L)
                b.putLong(0L)
            } else {
                b.putInt(0)
                b.putInt(0)
            }
            b.putShort(ev[i * 3].toShort())
            b.putShort(ev[i * 3 + 1].toShort())
            b.putInt(ev[i * 3 + 2])
        }
        return try {
            out.write(b.array())
            evSent += n
            true
        } catch (t: Throwable) {
            evFails++
            evLastErr = describe(t)
            false
        }
    }

    // Antes de cada valor se repite el hueco (el sistema ignora la repetición): si el controlador de la pantalla
    // cambia de hueco justo en medio, el valor no cae en el dedo de otro.
    private fun evDownFrame(rx: Int, ry: Int, tid: Int): IntArray {
        val d = evDev ?: return IntArray(0)
        val l = ArrayList<Int>()
        fun add(t: Int, c: Int, v: Int) {
            l.add(t)
            l.add(c)
            l.add(v)
        }
        add(EV_ABS, A_SLOT, evSlot)
        add(EV_ABS, A_TRACK, tid)
        add(EV_ABS, A_SLOT, evSlot)
        add(EV_ABS, A_X, rx)
        add(EV_ABS, A_SLOT, evSlot)
        add(EV_ABS, A_Y, ry)
        if (d.major > 0) {
            add(EV_ABS, A_SLOT, evSlot)
            add(EV_ABS, A_MAJOR, maxOf(1, minOf(d.major, 12)))
        }
        if (d.press > 0) {
            add(EV_ABS, A_SLOT, evSlot)
            add(EV_ABS, A_PRESS, maxOf(1, d.press / 4))
        }
        add(EV_SYN, 0, 0)
        return l.toIntArray()
    }

    private fun evMoveFrame(rx: Int, ry: Int): IntArray {
        return intArrayOf(
            EV_ABS, A_SLOT, evSlot,
            EV_ABS, A_X, rx,
            EV_ABS, A_SLOT, evSlot,
            EV_ABS, A_Y, ry,
            EV_SYN, 0, 0
        )
    }

    private fun evUpFrame(): IntArray {
        return intArrayOf(
            EV_ABS, A_SLOT, evSlot,
            EV_ABS, A_TRACK, -1,
            EV_SYN, 0, 0
        )
    }

    // Convierte un punto de la pantalla (en la rotación actual) a las unidades del panel táctil, que siempre
    // están en la orientación natural del teléfono
    private fun evRaw(x: Float, y: Float): IntArray {
        val d = evDev ?: return intArrayOf(0, 0)
        val sw = maxOf(1, evW).toFloat()
        val sh = maxOf(1, evH).toFloat()
        val nx: Float
        val ny: Float
        when (evRot) {
            1 -> {
                nx = 1f - y / sh
                ny = x / sw
            }
            2 -> {
                nx = 1f - x / sw
                ny = 1f - y / sh
            }
            3 -> {
                nx = y / sh
                ny = 1f - x / sw
            }
            else -> {
                nx = x / sw
                ny = y / sh
            }
        }
        val rx = Math.round(d.minX + nx.coerceIn(0f, 1f) * (d.maxX - d.minX))
        val ry = Math.round(d.minY + ny.coerceIn(0f, 1f) * (d.maxY - d.minY))
        return intArrayOf(rx, ry)
    }

    private fun evSend(action: Int, x: Float, y: Float) {
        val d = evDev ?: return
        if (evOut == null) return
        if (action == MotionEvent.ACTION_DOWN) {
            val c = evRaw(x, y)
            evLastRx = c[0]
            evLastRy = c[1]
            val span = minOf(50, maxOf(1, d.trMax))
            val tid = maxOf(0, d.trMax - (evTid++ % span))
            evIsDown = true
            evWrite(evDownFrame(c[0], c[1], tid))
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (!evIsDown) return
            val c = evRaw(x, y)
            evWrite(evMoveFrame(c[0], c[1]))
        } else if (action == MotionEvent.ACTION_UP) {
            if (!evIsDown) return
            evIsDown = false
            evWrite(evUpFrame())
        }
    }

    override fun evConfig(rot: Int, w: Int, h: Int) {
        evRot = rot
        evW = w
        evH = h
    }

    override fun evReport(): String {
        return evLines.joinToString("\n")
    }

    private fun sendLocked(action: Int, x: Float, y: Float, dev: Int) {
        lastX = x
        lastY = y
        lastDev = dev
        if (dev == EV_DEV) {
            evSend(action, x, y)
            return
        }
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
            (if (lastErr.isEmpty()) "" else ", ultimo error " + lastErr) +
            ", " + evInfo +
            (if (evSent > 0 || evFails > 0) " (eventos " + evSent + ", fallos " + evFails +
                (if (evLastErr.isEmpty()) "" else ", " + evLastErr) +
                ", ultimo punto del panel " + evLastRx + "," + evLastRy + " con rot " + evRot + " y pantalla " + evW + "x" + evH + ")"
            else "")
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
