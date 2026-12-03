package com.metavitae.nightlifelab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager

/**
 * Keeps the night running when the MC's phone is locked, asleep or showing another app (seen twice on Dec 2 2026: a locked
 * 8T cut the door off the Wi-Fi, and every TV and game lost Nightlife). Like a music player: a running notification keeps
 * Android from cutting this app's network, a wake lock keeps the CPU awake, and a Wi-Fi lock keeps the Wi-Fi up.
 * The door (LiveServer) and Kithe Link (Net) live in this app's process; this service only keeps that process awake.
 */
class NightService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("night", "The night is running", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, ConsoleActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "night").setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true).setContentIntent(open)
            .setContentTitle("Nightlife: the night is running").setContentText("TVs and games stay connected, even with the screen off").build()
        startForeground(8, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (wake == null) wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nightlife:night").apply { acquire() }
        @Suppress("DEPRECATION")
        if (wifi == null) wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "nightlife:night").apply { acquire() }
        Diary.note("night service on: the door stays open with the screen off")
        return START_STICKY
    }

    override fun onDestroy() {
        try { wake?.release() } catch (_: Exception) {}; try { wifi?.release() } catch (_: Exception) {}
        Diary.note("night service off")
        super.onDestroy()
    }
}
