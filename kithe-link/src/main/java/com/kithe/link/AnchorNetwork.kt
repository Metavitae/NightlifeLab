package com.kithe.link

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler

/**
 * Link 1, the anchor: the MC phone makes its OWN little network with Android's "local-only hotspot"
 * (an app may start this one by itself; the normal hotspot needs a person in Settings, Nov 17).
 * Android picks the name and password; the host hands them to guests over Bluetooth or Wi-Fi (CRED frame).
 * The guest asks Android to join; Android shows ONE question ("Connect to device?") the first time.
 */
@SuppressLint("MissingPermission")
class AnchorNetwork(private val ctx: Context, private val handler: Handler, private val onState: (String) -> Unit) {
    data class Cred(val ssid: String, val pass: String, val security: Int)

    @Volatile var cred: Cred? = null; private set
    @Volatile var network: Network? = null; private set       // guest: the joined anchor network
    @Volatile var hostIface: String? = null; private set     // host: the hotspot's interface name
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var request: ConnectivityManager.NetworkCallback? = null
    private var askedFor: Cred? = null
    private var retried = false
    @Volatile var state = "off"; private set
    private fun set(s: String) { if (s != state) { state = s; onState(s) } }

    // ---------- host ----------
    fun hostStart(staIface: () -> String?) {
        staProvider = staIface
        if (reservation != null) return
        val wm = ctx.getSystemService(WifiManager::class.java) ?: return set("no Wi-Fi on this phone")
        set("starting its own network")
        try {
            wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    val c = r.softApConfiguration
                    val ssid = if (Build.VERSION.SDK_INT >= 33) c.wifiSsid?.toString()?.trim('"') else @Suppress("DEPRECATION") c.ssid
                    cred = Cred(ssid ?: "", c.passphrase ?: "", c.securityType)
                    handler.postDelayed({ hostIface = findApIface(staIface()); set("own network up: ${cred?.ssid} (${hostIface ?: "interface?"})") }, 800)
                }
                override fun onStopped() { reservation = null; cred = null; hostIface = null; set("own network stopped by Android") }
                override fun onFailed(reason: Int) { set("own network failed: " + failName(reason)) }
            }, handler)
        } catch (e: SecurityException) { set("needs the Nearby devices permission") }
        catch (e: Exception) { set("own network error: ${e.message}") }
    }

    /** The hotspot's interface: an up Wi-Fi-ish interface that is not the phone's normal Wi-Fi and not Wi-Fi Direct. */
    private fun findApIface(sta: String?): String? = try {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && it.name != sta && !it.name.startsWith("p2p") && NetUtil.isUsable(it.name) &&
                it.interfaceAddresses.any { a -> a.broadcast != null } }
            .map { it.name }.firstOrNull { it.startsWith("ap") || it.startsWith("swlan") || it.startsWith("wlan") }
    } catch (_: Exception) { null }

    /** Host: switch its own network off (for fallback tests); [hostStart] brings it back. */
    fun hostStop() {
        try { reservation?.close() } catch (_: Exception) {}
        reservation = null; cred = null; hostIface = null
        set("own network switched off")
    }

    private var staProvider: () -> String? = { null }

    /** Finds the interface late if it was not up yet right after starting (Nov 17: "interface?"). */
    fun hostBroadcasts(): List<java.net.InetAddress> {
        if (hostIface == null && reservation != null) hostIface = findApIface(staProvider())?.also { set("own network up: ${cred?.ssid} ($it)") }
        return hostIface?.let { n -> NetUtil.ifaceBroadcasts { it == n } }.orEmpty()
    }

    // ---------- guest ----------
    /** Asks Android to join the host's network. Asked once per credential, so the guest is not pestered. */
    fun guestJoin(c: Cred) {
        if (askedFor == c) return
        if (askedFor != null && askedFor != c) retried = false   // a new host network: fresh start
        askedFor = c
        val cm = NetUtil.cm(ctx) ?: return
        request?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {} }
        val spec = WifiNetworkSpecifier.Builder().setSsid(c.ssid).apply {
            if (c.security == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE) setWpa3Passphrase(c.pass) else setWpa2Passphrase(c.pass)
        }.build()
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { network = n; set("joined the host's network") }
            // Let go AT ONCE when the host's network is gone: while an app holds this request, Android keeps the
            // phone off its normal Wi-Fi (Nov 17: the POCO stayed off home Wi-Fi after the host stopped).
            override fun onLost(n: Network) { if (network == n) network = null; release(); set("host's network lost; back to normal Wi-Fi") }
            override fun onUnavailable() { network = null; release(); set("could not join (declined or out of reach)") }
        }
        request = cb
        set("asking Android to join ${c.ssid}")
        try { cm.requestNetwork(req, cb, handler) } catch (e: Exception) { set("join error: ${e.message}") }
    }

    /** Drops the join request so Android returns the phone to its normal Wi-Fi. A new CRED may ask ONE more time, 60 s later. */
    private fun release() {
        request?.let { try { NetUtil.cm(ctx)?.unregisterNetworkCallback(it) } catch (_: Exception) {} }
        request = null
        if (retried) return
        retried = true                                   // one retry per host network, so guests are not pestered
        handler.postDelayed({ if (request == null) askedFor = null }, 60_000)
    }

    /** A fresh try (e.g. the guest tapped Cancel and now wants it). */
    fun forgetAsk() { askedFor = null }

    fun guestBroadcasts(): List<java.net.InetAddress> = network?.let { NetUtil.broadcastOf(NetUtil.cm(ctx)?.getLinkProperties(it)) }.orEmpty()

    fun stop() {
        try { reservation?.close() } catch (_: Exception) {}
        reservation = null; cred = null; hostIface = null
        request?.let { try { NetUtil.cm(ctx)?.unregisterNetworkCallback(it) } catch (_: Exception) {} }
        request = null; network = null; askedFor = null; retried = false
        set("off")
    }

    private fun failName(r: Int) = when (r) {
        WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL -> "no free Wi-Fi channel"
        WifiManager.LocalOnlyHotspotCallback.ERROR_GENERIC -> "Android said no (generic)"
        WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> "the normal hotspot is on"
        WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED -> "hotspots are not allowed on this phone"
        else -> "code $r"
    }
}
