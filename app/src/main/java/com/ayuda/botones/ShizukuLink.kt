package com.ayuda.botones

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku

// Parte de la app que habla con Shizuku (motor avanzado): pide permiso, arranca el servicio de toques y le manda órdenes.
object ShizukuLink {
    private const val REQ = 4242

    @Volatile
    var service: IInputService? = null

    @Volatile
    var info: String = ""

    // El motor nativo (evdev) pudo abrir la pantalla táctil para escribir
    @Volatile
    var evOk = false

    var onChange: (() -> Unit)? = null

    private var started = false
    private var bound = false
    private var args: Shizuku.UserServiceArgs? = null
    private var failNoted = false

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                val s = IInputService.Stub.asInterface(binder)
                service = s
                info = try {
                    s.info()
                } catch (t: Throwable) {
                    "sin datos"
                }
                failNoted = false
                evOk = info.contains("evdev OK")
                try {
                    val rep = s.evReport()
                    if (rep.isNotEmpty()) {
                        for (ln in rep.split("\n")) FireService.note(ln)
                    }
                } catch (_: Throwable) {
                }
                if (info.contains("via FALLO") && !evOk) {
                    // El servicio arrancó pero este Android no dejó inyectar toques: se sigue con accesibilidad
                    service = null
                    FireService.note("shizuku: este Android no dejó inyectar toques (" + info + "); uso accesibilidad")
                } else {
                    FireService.note("shizuku: listo (" + info + ")")
                }
            } else {
                FireService.note("shizuku: el servicio no respondió")
            }
            onChange?.invoke()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
            FireService.note("shizuku: servicio desconectado")
            onChange?.invoke()
        }
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener {
        FireService.note("shizuku: conectado")
        onChange?.invoke()
    }

    private val binderDead = Shizuku.OnBinderDeadListener {
        service = null
        bound = false
        FireService.note("shizuku: se apagó")
        onChange?.invoke()
    }

    private val permResult = Shizuku.OnRequestPermissionResultListener { _, result ->
        FireService.note("shizuku: permiso " + (if (result == PackageManager.PERMISSION_GRANTED) "concedido" else "negado"))
        onChange?.invoke()
    }

    // Se llama al abrir la app y al conectar el servicio; solo hace algo la primera vez
    fun init() {
        if (started) return
        started = true
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceived)
            Shizuku.addBinderDeadListener(binderDead)
            Shizuku.addRequestPermissionResultListener(permResult)
        } catch (t: Throwable) {
            FireService.note("shizuku: no pude iniciar: " + t.javaClass.simpleName)
        }
    }

    fun running(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (t: Throwable) {
            false
        }
    }

    fun granted(): Boolean {
        return try {
            running() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            false
        }
    }

    fun ready(): Boolean = service != null

    fun requestPermission() {
        try {
            if (running()) Shizuku.requestPermission(REQ)
        } catch (t: Throwable) {
            FireService.note("shizuku: no pude pedir permiso: " + t.javaClass.simpleName)
        }
    }

    // Arranca el servicio de toques dentro de Shizuku (si ya hay permiso)
    fun tryBind(ctx: Context) {
        if (service != null || bound) return
        if (!granted()) return
        try {
            @Suppress("DEPRECATION")
            val code = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode
            val a = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, InputService::class.java.name))
                .daemon(false)
                .processNameSuffix("input")
                .debuggable(false)
                .version(code)
            args = a
            bound = true
            Shizuku.bindUserService(a, conn)
            FireService.note("shizuku: arrancando el servicio de toques...")
        } catch (t: Throwable) {
            bound = false
            FireService.note("shizuku: no pude arrancar el servicio: " + t.javaClass.simpleName + " " + t.message)
        }
    }

    fun release() {
        try {
            val a = args
            if (a != null) Shizuku.unbindUserService(a, conn, true)
        } catch (_: Throwable) {
        }
        service = null
        bound = false
        args = null
    }

    private fun fail(t: Throwable) {
        service = null
        bound = false
        if (!failNoted) {
            failNoted = true
            FireService.note("shizuku: se perdió la conexión (" + t.javaClass.simpleName + ")")
        }
        onChange?.invoke()
    }

    fun touch(action: Int, x: Float, y: Float, dev: Int) {
        try {
            service?.touch(action, x, y, dev)
        } catch (t: Throwable) {
            fail(t)
        }
    }

    fun taps(on: Boolean, x: Float, y: Float, periodMs: Int, dev: Int) {
        try {
            service?.taps(on, x, y, periodMs, dev)
        } catch (t: Throwable) {
            fail(t)
        }
    }

    fun setTarget(x: Float, y: Float) {
        try {
            service?.setTarget(x, y)
        } catch (t: Throwable) {
            fail(t)
        }
    }

    fun evConfig(rot: Int, w: Int, h: Int) {
        try {
            service?.evConfig(rot, w, h)
        } catch (t: Throwable) {
            fail(t)
        }
    }

    fun ping() {
        try {
            service?.ping()
        } catch (t: Throwable) {
            fail(t)
        }
    }
}
