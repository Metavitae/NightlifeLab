package com.kithe.link

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper

/**
 * The extra: Wi-Fi Direct. The host makes a group; its name and password go to guests by CRED (like the anchor),
 * and a guest joins with them, so the host is not asked "accept invitation?". The group owner is 192.168.49.1.
 */
@SuppressLint("MissingPermission")
class WifiDirectGroup(private val ctx: Context, private val onState: (String) -> Unit) {
    private val p2p = ctx.getSystemService(WifiP2pManager::class.java)
    private var ch: WifiP2pManager.Channel? = null
    @Volatile var cred: AnchorNetwork.Cred? = null; private set
    @Volatile var joined = false; private set
    @Volatile var joinedAt = 0L; private set
    private var askedFor: AnchorNetwork.Cred? = null
    @Volatile var state = "off"; private set
    private fun set(s: String) { if (s != state) { state = s; onState(s) } }

    private fun channel(): WifiP2pManager.Channel? = ch ?: p2p?.initialize(ctx, Looper.getMainLooper()) { set("Wi-Fi Direct channel lost") }?.also { ch = it }

    private fun al(ok: () -> Unit, what: String) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = ok()
        override fun onFailure(reason: Int) = set("$what failed: " + when (reason) {
            WifiP2pManager.P2P_UNSUPPORTED -> "not supported"; WifiP2pManager.BUSY -> "busy"; WifiP2pManager.ERROR -> "error"; else -> "code $reason" })
    }

    fun hostStart() {
        val c = channel() ?: return set("no Wi-Fi Direct on this phone")
        set("making a group")
        try {
            p2p!!.removeGroup(c, null)
            p2p.createGroup(c, al({ readGroup(0) }, "group"))
        } catch (e: SecurityException) { set("needs the Nearby devices permission") }
    }

    private fun readGroup(tries: Int) {
        val c = ch ?: return
        try {
            p2p!!.requestGroupInfo(c) { g ->
                if (g == null || g.passphrase.isNullOrEmpty()) { if (tries < 10) android.os.Handler(Looper.getMainLooper()).postDelayed({ readGroup(tries + 1) }, 500) else set("group has no name"); return@requestGroupInfo }
                cred = AnchorNetwork.Cred(g.networkName, g.passphrase, 0)
                set("group up: ${g.networkName} (${g.`interface`})")
            }
        } catch (_: SecurityException) { set("needs the Nearby devices permission") }
    }

    fun guestJoin(cr: AnchorNetwork.Cred) {
        if (askedFor == cr) return
        askedFor = cr
        val c = channel() ?: return set("no Wi-Fi Direct on this phone")
        val cfg = WifiP2pConfig.Builder().setNetworkName(cr.ssid).setPassphrase(cr.pass).enablePersistentMode(false).build()
        set("joining group ${cr.ssid}")
        try { p2p!!.connect(c, cfg, al({ joined = true; joinedAt = android.os.SystemClock.elapsedRealtime(); set("joined group ${cr.ssid}") }, "join")) }
        catch (e: SecurityException) { set("needs the Nearby devices permission") }
    }

    fun broadcasts() = NetUtil.ifaceBroadcasts { it.startsWith("p2p") }

    /** Guest: the host's group is gone; forget it so the next CRED (e.g. over Bluetooth) joins the new one. */
    fun guestForget() {
        if (!joined && askedFor == null) return
        ch?.let { c -> try { p2p?.cancelConnect(c, null); p2p?.removeGroup(c, null) } catch (_: Exception) {} }
        joined = false; askedFor = null
        set("lost the host's group; waiting for its new one")
    }

    fun stop() {
        ch?.let { c -> try { p2p?.removeGroup(c, null); p2p?.cancelConnect(c, null) } catch (_: Exception) {} }
        cred = null; joined = false; askedFor = null
        set("off")
    }

    companion object { const val OWNER_IP = "192.168.49.1" }
}
