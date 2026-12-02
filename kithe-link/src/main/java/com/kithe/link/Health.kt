package com.kithe.link

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.bluetooth.BluetoothManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build

/** What stops a link before it starts, in plain words a guest understands (Nov 17: Bluetooth was off and nothing said so). */
object Health {
    fun neededPermissions(): Array<String> = buildList {
        if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_ADVERTISE); add(Manifest.permission.BLUETOOTH_CONNECT) }
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES) else add(Manifest.permission.ACCESS_FINE_LOCATION)
    }.toTypedArray()

    fun missingPermissions(c: Context) = neededPermissions().filter { c.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    fun bluetoothOn(c: Context) = try { c.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true } catch (_: Exception) { false }
    fun hasBluetooth(c: Context) = c.getSystemService(BluetoothManager::class.java)?.adapter != null
    fun wifiOn(c: Context) = c.getSystemService(WifiManager::class.java)?.isWifiEnabled == true

    fun warnings(c: Context, enabled: Set<LinkKind>): List<String> = buildList {
        val miss = missingPermissions(c)
        if (miss.isNotEmpty()) add("Permission missing: " + miss.joinToString { it.substringAfterLast('.').replace('_', ' ').lowercase() })
        if (LinkKind.BLUETOOTH in enabled) {
            if (!hasBluetooth(c)) add("This phone has no Bluetooth")
            else if (!bluetoothOn(c)) add("Bluetooth is OFF: the last-resort link cannot work")
        }
        val wifiKinds = enabled.any { it != LinkKind.BLUETOOTH }
        if (wifiKinds && !wifiOn(c)) add("Wi-Fi is OFF: only Bluetooth can work")
        if (LinkKind.VENUE_WIFI in enabled && wifiOn(c) && NetUtil.wifiNetwork(c) == null) add("Not on any Wi-Fi network: the venue link waits")
        if (Build.VERSION.SDK_INT < 33) {
            val lm = c.getSystemService(LocationManager::class.java)
            if (lm != null && !lm.isLocationEnabled) add("Location is OFF: older Android needs it to find phones")
        }
    }
}
