package com.ayuda.botones

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

// Estado de la captura de pantalla que alimenta la lupa (la captura vive mientras el servicio de abajo esté encendido)
object LensCapture {
    @Volatile var projection: MediaProjection? = null
    @Volatile var display: VirtualDisplay? = null

    fun stop() {
        try { display?.release() } catch (_: Throwable) {}
        display = null
        val p = projection
        projection = null
        try { p?.stop() } catch (_: Throwable) {}
    }
}

// Servicio en primer plano que Android exige para capturar la pantalla
class CaptureService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i == null || i.getBooleanExtra("stop", false)) {
            LensCapture.stop()
            FireService.instance?.lensRefresh()
            try { stopForeground(true) } catch (_: Throwable) {}
            stopSelf()
            return START_NOT_STICKY
        }
        val code = i.getIntExtra("code", 0)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra("data", Intent::class.java)
        else i.getParcelableExtra("data")
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val b: Notification.Builder
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel("lupa", "Lupa", NotificationManager.IMPORTANCE_LOW))
                b = Notification.Builder(this, "lupa")
            } else {
                @Suppress("DEPRECATION")
                b = Notification.Builder(this)
            }
            val n = b.setContentTitle("Lupa activa").setContentText("Capturando la pantalla para el zoom")
                .setSmallIcon(android.R.drawable.ic_menu_view).build()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(7, n)
            }
            if (data == null) throw IllegalStateException("sin datos del permiso")
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mgr.getMediaProjection(code, data)
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    LensCapture.display = null
                    LensCapture.projection = null
                    FireService.note("lupa: la captura se detuvo")
                    FireService.instance?.lensRefresh()
                }
            }, Handler(Looper.getMainLooper()))
            LensCapture.projection = mp
            FireService.note("lupa: captura autorizada")
        } catch (t: Throwable) {
            FireService.note("lupa: no pude iniciar la captura (" + t.javaClass.simpleName + " " + t.message + ")")
            stopSelf()
        }
        FireService.instance?.lensRefresh()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        LensCapture.stop()
        FireService.instance?.lensRefresh()
        super.onDestroy()
    }
}
