package com.kithe.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** Finding the right network and broadcast address for each kind of Wi-Fi link. */
object NetUtil {
    private val SKIP = listOf("lo", "rmnet", "ccmni", "dummy", "tun", "ifb", "v4-", "clat", "radio", "bt-pan", "rndis", "usb")

    fun cm(c: Context) = c.getSystemService(ConnectivityManager::class.java)

    /** The phone's ordinary Wi-Fi connection (the venue's Wi-Fi), never [except] (the anchor network). */
    fun wifiNetwork(c: Context, except: Network? = null): Network? {
        val cm = cm(c) ?: return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n ->
            n != except && cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    fun ifaceOf(c: Context, n: Network?): String? = n?.let { cm(c)?.getLinkProperties(it)?.interfaceName }

    fun broadcastOf(lp: LinkProperties?): List<InetAddress> = lp?.linkAddresses.orEmpty().mapNotNull { la ->
        val a = la.address as? Inet4Address ?: return@mapNotNull null
        val ip = a.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }
        val mask = if (la.prefixLength == 0) 0 else -1 shl (32 - la.prefixLength)
        val bc = ip or mask.inv()
        InetAddress.getByAddress(byteArrayOf((bc ushr 24).toByte(), (bc ushr 16).toByte(), (bc ushr 8).toByte(), bc.toByte()))
    }

    /** Broadcast addresses of the interfaces whose name passes [pick]. */
    fun ifaceBroadcasts(pick: (String) -> Boolean): List<InetAddress> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback && pick(it.name) && SKIP.none { s -> it.name.startsWith(s) } }
            .flatMap { n -> n.interfaceAddresses.mapNotNull { it.broadcast } }.distinct()
    } catch (_: Exception) { emptyList() }

    fun ipv4s(name: String): List<String> = try {
        NetworkInterface.getByName(name)?.inetAddresses?.toList().orEmpty().filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
    } catch (_: Exception) { emptyList() }

    fun isMine(a: InetAddress) = try { NetworkInterface.getByInetAddress(a) != null } catch (_: Exception) { false }

    fun isUsable(name: String) = SKIP.none { name.startsWith(it) }
}
