package com.metavitae.nightlifelab

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import java.io.ByteArrayOutputStream

/**
 * The live picture for TV browsers: this phone's screen (the game's WATCH screen during a match) as JPEGs for LiveServer.
 * Android asks the MC once when it starts (choose the whole screen); it then runs all night.
 * Pictures are made only while a TV browser is taking the stream: 1280 x 720, up to 12 a second.
 */
class LiveService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val thread = HandlerThread("live").apply { start() }
    private val h = Handler(thread.looper)
    private var lastAt = 0L

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("live", "Live picture for the TVs", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "live").setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle("Nightlife: sending the live picture to the TVs").setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(7, n)
        val data = dataOf(i)
        val code = i?.getIntExtra("code", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        if (data == null || projection != null) return START_NOT_STICKY
        try {
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            projection = p
            p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { Diary.note("live picture stopped by Android"); stopSelf() } }, h)
            val w = 1280; val hh = 720
            val r = ImageReader.newInstance(w, hh, PixelFormat.RGBA_8888, 2); reader = r
            r.setOnImageAvailableListener({ rd -> grab(rd) }, h)
            display = p.createVirtualDisplay("nightlife-live", w, hh, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, h)
            LiveServer.live = true
            Diary.note("live picture on")
        } catch (e: Exception) { Diary.note("live picture failed: ${e.javaClass.simpleName} ${e.message}"); stopSelf() }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun dataOf(i: Intent?): Intent? = if (Build.VERSION.SDK_INT >= 33) i?.getParcelableExtra("data", Intent::class.java) else i?.getParcelableExtra("data")

    private fun grab(rd: ImageReader) {
        val img = try { rd.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            val now = SystemClock.uptimeMillis()
            if (LiveServer.streams <= 0 || now - lastAt < 80) return
            lastAt = now
            val pl = img.planes[0]; val ps = pl.pixelStride; val rs = pl.rowStride
            val bmp = Bitmap.createBitmap(rs / ps, img.height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(pl.buffer)
            val crop = if (bmp.width != img.width) Bitmap.createBitmap(bmp, 0, 0, img.width, img.height) else bmp
            val out = ByteArrayOutputStream(120_000)
            crop.compress(Bitmap.CompressFormat.JPEG, 62, out)
            LiveServer.screenFrame(out.toByteArray())
            if (crop !== bmp) crop.recycle(); bmp.recycle()
        } catch (e: Exception) { Diary.note("live picture frame error: ${e.javaClass.simpleName}") } finally { img.close() }
    }

    override fun onDestroy() {
        LiveServer.live = false
        display?.release(); reader?.close(); projection?.stop(); projection = null
        thread.quitSafely()
        super.onDestroy()
    }
}
