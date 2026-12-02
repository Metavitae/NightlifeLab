package com.kithe.link

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.security.SecureRandom

/**
 * KITHE LINK: one way for every Kithe app (Nightlife's MC console, Marblation, Classic Casino, SSGP, The Hunt...)
 * to connect phones with no internet.
 *
 * - Every enabled link runs at the same time. Each phone says hello on each link twice a second.
 * - For each peer the best ALIVE link is used, in [order] (founder's order: anchor, venue Wi-Fi, Bluetooth).
 *   A dead link falls back by itself within about 1.5 s; a better link coming back is climbed to by itself.
 * - The host (MC phone) makes its own network and hands guests its name and password (over Bluetooth or Wi-Fi);
 *   the guest's phone then joins it with one Android question.
 * - Rooms: the host picks a random room; a guest locks onto the first host it hears, so venues don't mix.
 *
 * Callbacks arrive on Kithe Link's own thread, not the screen's.
 */
class KitheLink(
    context: Context,
    val role: Role,
    val name: String,
    val enabled: Set<LinkKind>,
    val order: List<LinkKind> = LinkKind.DEFAULT_ORDER,
    private val listener: Listener,
) {
    interface Listener {
        fun onMessage(from: Long, via: LinkKind, payload: ByteArray) {}
        fun onPeerVia(peer: Long, name: String, old: LinkKind?, new: LinkKind?) {}
        fun onEvent(kind: LinkKind?, text: String) {}
    }
    data class PeerView(val id: Long, val name: String, val role: String, val via: LinkKind?, val alive: List<LinkKind>)

    private val ctx = context.applicationContext
    val myId: Long = SecureRandom().nextLong().let { if (it == 0L) 1L else it }
    @Volatile var room: Int = if (role == Role.HOST) (SecureRandom().nextInt() or 1) else 0; private set
    private val thread = HandlerThread("kithe-link").apply { start() }
    private val h = Handler(thread.looper)
    private val peers = PeerTable()
    @Volatile private var running = false
    private var ticks = 0L
    /** Low-latency Wi-Fi while linked (Nov 17 outdoors: 0.5-1.9 s pauses when no Wi-Fi network was around,
     *  likely Android searching for networks). Android honours it only while the app is in front with the screen on. */
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    private val sink = object : TransportSink {
        override fun onFrame(kind: LinkKind, addr: String, bytes: ByteArray, len: Int) {
            val f = Frame.decode(bytes, len) ?: return
            if (f.from == myId) return
            h.post { handle(kind, addr, f) }
        }
        override fun onState(kind: LinkKind, text: String) = event(kind, text)
    }

    val anchor = AnchorNetwork(ctx, h) { event(LinkKind.ANCHOR, it) }
    val direct = WifiDirectGroup(ctx) { event(LinkKind.WIFI_DIRECT, it) }

    private fun staIface() = NetUtil.ifaceOf(ctx, NetUtil.wifiNetwork(ctx, anchor.network))

    val transports: Map<LinkKind, Transport> = buildMap {
        if (LinkKind.VENUE_WIFI in enabled) put(LinkKind.VENUE_WIFI, LanTransport(ctx, LinkKind.VENUE_WIFI, sink,
            network = { if (role == Role.GUEST) NetUtil.wifiNetwork(ctx, anchor.network) else null },
            targets = { staIface()?.let { s -> NetUtil.ifaceBroadcasts { it == s } }.orEmpty() }))
        if (LinkKind.ANCHOR in enabled) put(LinkKind.ANCHOR, LanTransport(ctx, LinkKind.ANCHOR, sink,
            network = { if (role == Role.GUEST) anchor.network else null },
            targets = { if (role == Role.HOST) anchor.hostBroadcasts() else anchor.guestBroadcasts() }))
        if (LinkKind.WIFI_DIRECT in enabled) put(LinkKind.WIFI_DIRECT, LanTransport(ctx, LinkKind.WIFI_DIRECT, sink,
            network = { null },
            targets = { direct.broadcasts() + if (role == Role.GUEST && direct.joined) listOf(java.net.InetAddress.getByName(WifiDirectGroup.OWNER_IP)) else emptyList() }))
        if (LinkKind.BLUETOOTH in enabled) put(LinkKind.BLUETOOTH, BleTransport(ctx, role, { room }, sink))
    }

    fun start() {
        if (running) return
        running = true
        try {
            wifiLock = ctx.getSystemService(android.net.wifi.WifiManager::class.java)
                ?.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "kithe-link")
                ?.apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) {}
        event(null, "start as ${role.name.lowercase()} · links ${enabled.joinToString(" ") { it.code }} · ${Build.MODEL}")
        h.post {
            transports.values.forEach { it.start() }
            if (role == Role.HOST) {
                if (LinkKind.ANCHOR in enabled) anchor.hostStart { staIface() }
                if (LinkKind.WIFI_DIRECT in enabled) Handler(Looper.getMainLooper()).post { direct.hostStart() }
            }
            h.post(tick)
        }
    }

    private val tick = object : Runnable { override fun run() {
        if (!running) return
        ticks++
        transports.values.forEach { it.tick() }
        val hello = Frame(Frame.HELLO, room, myId, "$name|${role.name}".toByteArray()).encode()
        for ((k, t) in transports) {
            t.send(null, hello)                                              // to be found
            if (k != LinkKind.BLUETOOTH) peers.snapshot().forEach { p -> p.routes[k]?.let { t.send(it.addr, hello) } } // reliable
        }
        if (role == Role.HOST && ticks % 4 == 0L) sendCreds(null)
        val now = SystemClock.elapsedRealtime()
        // Guest: Wi-Fi Direct joined but the host has been silent on it for 8 s -> its group is gone; rejoin the new one.
        if (role == Role.GUEST && LinkKind.WIFI_DIRECT in enabled && direct.joined) {
            val heard = peers.snapshot().filter { it.role == "HOST" }.mapNotNull { it.routes[LinkKind.WIFI_DIRECT]?.lastHeard }.maxOrNull()
            // ...but not in the first 10 s after joining (Nov 17: it forgot a group it had joined 0.4 s before).
            if (heard != null && now - heard > 8_000 && now - direct.joinedAt > 10_000) Handler(Looper.getMainLooper()).post { direct.guestForget() }
        }
        for (c in peers.sweep(now, order)) {
            event(c.new ?: c.old, "${c.peer.name.ifEmpty { "peer" }}: ${c.old?.code ?: "-"} -> ${c.new?.code ?: "lost"}")
            listener.onPeerVia(c.peer.id, c.peer.name, c.old, c.new)
        }
        h.postDelayed(this, 500)
    } }

    private fun sendCreds(toPeer: PeerTable.Peer?) {
        val list = buildList {
            anchor.cred?.let { add("A|${it.ssid}|${it.pass}|${it.security}") }
            direct.cred?.let { add("D|${it.ssid}|${it.pass}|0") }
        }
        if (list.isEmpty()) return
        for (s in list) {
            val f = Frame(Frame.CRED, room, myId, s.toByteArray()).encode()
            for ((k, t) in transports) {
                if (toPeer == null) t.send(null, f) else toPeer.routes[k]?.let { t.send(it.addr, f) }
            }
        }
    }

    private fun handle(kind: LinkKind, addr: String, f: Frame) {
        val fromHost = f.type == Frame.CRED || (f.type == Frame.HELLO && String(f.payload).endsWith("|HOST"))
        if (role == Role.GUEST && room == 0 && fromHost) {
            room = f.room; event(null, "locked onto the host's room")
        }
        if (role == Role.HOST && f.room != room && f.room != 0) return
        if (role == Role.GUEST && f.room != room) return
        val now = SystemClock.elapsedRealtime()
        when (f.type) {
            Frame.HELLO -> {
                val parts = String(f.payload).split('|')
                val fresh = peers.peers[f.from]?.routes?.containsKey(kind) != true
                val p = peers.heard(f.from, kind, addr, now, parts.getOrNull(0), parts.getOrNull(1))
                if (fresh) {
                    event(kind, "heard ${p.name} on ${kind.title} ($addr)")
                    transports[kind]?.send(addr, Frame(Frame.HELLO, room, myId, "$name|${role.name}".toByteArray()).encode())
                    if (role == Role.HOST) sendCreds(p)
                }
            }
            Frame.CRED -> {
                peers.heard(f.from, kind, addr, now)
                if (role != Role.GUEST) return
                val s = String(f.payload).split('|')
                if (s.size < 4) return
                val c = AnchorNetwork.Cred(s[1], s[2], s[3].toIntOrNull() ?: 0)
                when (s[0]) {
                    "A" -> if (LinkKind.ANCHOR in enabled && anchor.network == null) anchor.guestJoin(c)
                    "D" -> if (LinkKind.WIFI_DIRECT in enabled && !direct.joined) Handler(Looper.getMainLooper()).post { direct.guestJoin(c) }
                }
            }
            Frame.DATA -> { peers.heard(f.from, kind, addr, now); listener.onMessage(f.from, kind, f.payload) }
            Frame.BYE -> { peers.peers.remove(f.from); event(kind, "a peer left") }
        }
    }

    /**
     * Sends [payload] to one peer ([to]) or everyone. [force] = use only that link (for tests);
     * otherwise each peer gets it on its best alive link. Returns how many peers it went to.
     */
    fun send(payload: ByteArray, to: Long? = null, force: LinkKind? = null): Int {
        val frame = Frame(Frame.DATA, room, myId, payload).encode()
        var n = 0
        for (p in peers.snapshot()) {
            if (to != null && p.id != to) continue
            val k = force ?: p.via ?: continue
            val addr = p.routes[k]?.addr ?: continue
            transports[k]?.send(addr, frame) ?: continue
            n++
        }
        return n
    }

    /** Host only: drop or bring back its own network (link 1), e.g. to test falling back and climbing back. */
    fun setOwnNetwork(on: Boolean) {
        if (role != Role.HOST || LinkKind.ANCHOR !in enabled) return
        h.post { if (on) anchor.hostStart { staIface() } else anchor.hostStop() }
    }

    /** Host only, for drop tests: switch Wi-Fi Direct's group or Bluetooth off and back on. */
    fun setDirect(on: Boolean) {
        if (role != Role.HOST || LinkKind.WIFI_DIRECT !in enabled) return
        Handler(Looper.getMainLooper()).post { if (on) direct.hostStart() else direct.stop() }
    }
    fun setBluetooth(on: Boolean) { val t = transports[LinkKind.BLUETOOTH] ?: return; h.post { if (on) t.start() else t.stop() } }

    fun peers(): List<PeerView> {
        val now = SystemClock.elapsedRealtime()
        return peers.snapshot().map { PeerView(it.id, it.name, it.role, it.via, peers.aliveKinds(it, now)) }
    }

    fun linkStates(): Map<LinkKind, String> = transports.mapValues { (k, t) ->
        when (k) {
            LinkKind.ANCHOR -> "${anchor.state} · ${t.state}"
            LinkKind.WIFI_DIRECT -> "${direct.state} · ${t.state}"
            else -> t.state
        }
    }

    fun warnings() = Health.warnings(ctx, enabled)

    fun stop() {
        if (!running) return
        val bye = Frame(Frame.BYE, room, myId, ByteArray(0)).encode()
        transports.values.forEach { it.send(null, bye) }
        running = false
        try { wifiLock?.release() } catch (_: Exception) {}
        wifiLock = null
        h.postDelayed({
            transports.values.forEach { it.stop() }
            anchor.stop()
            Handler(Looper.getMainLooper()).post { direct.stop() }
            peers.clear()
            event(null, "stopped")
            thread.quitSafely()
        }, 200)
    }

    private fun event(kind: LinkKind?, text: String) {
        Log.i("KitheLink", "${kind?.code ?: "-"} $text")
        listener.onEvent(kind, text)
    }
}
