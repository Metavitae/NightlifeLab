package com.kithe.link

import android.content.Context
import android.net.Network
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Wi-Fi link over UDP, used for the anchor network, the venue's Wi-Fi and Wi-Fi Direct (each on its own port).
 * Lesson from the Nov 17 tests: broadcast loses 3-15 % on these phones, direct sending loses nothing.
 * So broadcast is used ONLY to be found (the manager's hellos); everything else goes straight to the peer.
 *
 * [network] = the Android network to bind to (the guest's anchor or Wi-Fi network), null = no binding (host side).
 * [targets] = broadcast addresses for "everyone" on this link.
 */
class LanTransport(
    private val ctx: Context,
    override val kind: LinkKind,
    private val sink: TransportSink,
    private val network: () -> Network?,
    private val targets: () -> List<InetAddress>,
) : Transport {
    @Volatile private var sock: DatagramSocket? = null
    @Volatile private var running = false
    private var bound: Network? = null
    private var lock: WifiManager.MulticastLock? = null
    private val out = Executors.newSingleThreadExecutor { r -> Thread(r, "kl-${kind.code}-send").apply { isDaemon = true } }
    @Volatile override var state = "off"; private set
    @Volatile var sent = 0; private set
    @Volatile var sendErrors = 0; private set

    private fun set(s: String) { if (s != state) { state = s; sink.onState(kind, s) } }

    override fun start() {
        if (running) return
        running = true
        lock = ctx.applicationContext.getSystemService(WifiManager::class.java)?.createMulticastLock("kithe-${kind.code}")
            ?.apply { setReferenceCounted(false); try { acquire() } catch (_: Exception) {} }
        open()
    }

    private fun open() {
        try { sock?.close() } catch (_: Exception) {}
        sock = null
        val n = network()
        bound = n
        try {
            val s = DatagramSocket(null).apply { reuseAddress = true; broadcast = true }
            if (n != null) n.bindSocket(s)
            s.bind(InetSocketAddress(kind.port))
            sock = s
            set(if (n != null) "listening on its network" else "listening")
            thread(name = "kl-${kind.code}-recv", isDaemon = true) { readLoop(s) }
        } catch (e: Exception) { set("could not open: ${e.message}") }
    }

    private fun readLoop(s: DatagramSocket) {
        val buf = ByteArray(2048)
        while (running && !s.isClosed) {
            try {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                if (NetUtil.isMine(p.address)) continue
                sink.onFrame(kind, p.address.hostAddress ?: continue, buf.copyOf(p.length), p.length)
            } catch (_: Exception) { if (!running) break }
        }
    }

    /** Re-opens the socket when the network it should use changed (joined, lost, switched). */
    override fun tick() { if (running && network() != bound) open() }

    override fun send(to: String?, frame: ByteArray) {
        val s = sock ?: return
        out.execute {
            try {
                val dests = if (to != null) listOf(InetAddress.getByName(to)) else targets()
                for (d in dests) try { s.send(DatagramPacket(frame, frame.size, d, kind.port)); sent++ } catch (_: Exception) { sendErrors++ }
            } catch (_: Exception) { sendErrors++ }
        }
    }

    override fun stop() {
        running = false
        try { sock?.close() } catch (_: Exception) {}
        sock = null
        try { lock?.release() } catch (_: Exception) {}
        set("off")
    }
}
