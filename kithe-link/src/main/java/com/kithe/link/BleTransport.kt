package com.kithe.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.os.SystemClock
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * Bluetooth that STAYS Bluetooth (Nov 17: Android's Nearby link quietly moved "Bluetooth only" up to Wi-Fi,
 * and then did not come back when Wi-Fi went). Bluetooth Low Energy + an L2CAP channel:
 * the host advertises a tiny beacon (Kithe service id + its channel number + room), guests scan, connect
 * straight to that channel. No pairing, no "make this phone visible" question; only the Nearby devices permission.
 * Each connection has a small send queue; when it is full, the oldest race update is dropped (stale news).
 */
@SuppressLint("MissingPermission")
class BleTransport(private val ctx: Context, private val role: Role, private val room: () -> Int, private val sink: TransportSink) : Transport {
    override val kind = LinkKind.BLUETOOTH
    @Volatile override var state = "off"; private set
    @Volatile private var running = false

    private val adapter: BluetoothAdapter? get() = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private var server: BluetoothServerSocket? = null
    private val conns = ConcurrentHashMap<String, Conn>()
    private val connecting = ConcurrentHashMap.newKeySet<String>()
    private var advertising = false
    private var scanning = false
    private var lastScanStart = 0L

    private fun set(s: String) { if (s != state) { state = s; sink.onState(kind, s) } }

    inner class Conn(val addr: String, val sock: BluetoothSocket) {
        val q = LinkedBlockingQueue<ByteArray>(32)
        @Volatile var open = true
        fun startThreads() {
            thread(name = "kl-bt-read", isDaemon = true) {
                try {
                    val inp = DataInputStream(sock.inputStream)
                    while (open && running) {
                        val n = inp.readUnsignedShort()
                        val b = ByteArray(n); inp.readFully(b)
                        sink.onFrame(kind, addr, b, n)
                    }
                } catch (_: Exception) {}
                close()
            }
            thread(name = "kl-bt-write", isDaemon = true) {
                try {
                    val out = DataOutputStream(sock.outputStream)
                    while (open && running) {
                        val b = q.take()
                        if (b.isEmpty()) break
                        out.writeShort(b.size); out.write(b); out.flush()
                    }
                } catch (_: Exception) {}
                close()
            }
        }
        fun offer(b: ByteArray) { if (!q.offer(b)) { q.poll(); q.offer(b) } }
        fun close() {
            if (!open) return
            open = false; q.offer(ByteArray(0))
            try { sock.close() } catch (_: Exception) {}
            conns.remove(addr); refreshState()
        }
    }

    private fun refreshState() {
        if (!running) return
        val a = adapter
        set(when {
            a == null -> "this phone has no Bluetooth"
            !a.isEnabled -> "Bluetooth is OFF"
            conns.isNotEmpty() -> "linked to ${conns.size}"
            role == Role.HOST -> if (advertising) "waiting for guests" else "starting"
            else -> if (scanning) "looking for the host" else "starting"
        })
    }

    override fun start() {
        if (running) return
        running = true
        tick()
    }

    /** Keeps trying: Bluetooth may be switched on later, a guest may walk away and come back. */
    override fun tick() {
        if (!running) return
        val a = adapter
        if (a == null || !a.isEnabled) { if (server != null || advertising || scanning) tearDown(); refreshState(); return }
        try {
            if (role == Role.HOST) hostUp(a) else guestUp(a)
        } catch (e: SecurityException) { set("needs the Nearby devices permission") }
        catch (e: Exception) { set("error: ${e.message}") }
        refreshState()
    }

    private fun hostUp(a: BluetoothAdapter) {
        if (server == null) {
            val s = a.listenUsingInsecureL2capChannel()
            server = s
            thread(name = "kl-bt-accept", isDaemon = true) {
                while (running && server === s) {
                    try {
                        val c = s.accept()
                        val addr = c.remoteDevice.address
                        conns[addr]?.close()
                        Conn(addr, c).also { conns[addr] = it; it.startThreads() }
                        refreshState()
                    } catch (_: Exception) { break }
                }
            }
        }
        if (!advertising) {
            val psm = server!!.psm
            val data = ByteBuffer.allocate(6).putShort(psm.toShort()).putInt(room()).array()
            val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setConnectable(true).build()
            val ad = AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
                .addServiceData(ParcelUuid(SERVICE), data).build()
            a.bluetoothLeAdvertiser?.startAdvertising(settings, ad, advCb)
            advertising = true
        }
    }

    private val advCb = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) { advertising = false; set("beacon failed (code $errorCode)") }
    }

    private fun guestUp(a: BluetoothAdapter) {
        val now = SystemClock.elapsedRealtime()
        // Android allows 5 scan starts per 30 s; restart at most every 20 s to stay fresh.
        if (!scanning || now - lastScanStart > 20_000) {
            val sc = a.bluetoothLeScanner ?: return
            if (scanning) try { sc.stopScan(scanCb) } catch (_: Exception) {}
            // FILTERED scan (only Kithe's beacon): Android hides unfiltered results from apps in the background
            // (Nov 17, POCO: "Skipping client ... matches=false" while Link Lab was behind the Claude app).
            val filter = android.bluetooth.le.ScanFilter.Builder().setServiceData(ParcelUuid(SERVICE), ByteArray(0)).build()
            sc.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb)
            scanning = true; lastScanStart = now
        }
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val d = r.scanRecord?.getServiceData(ParcelUuid(SERVICE)) ?: return
            if (d.size < 6 || !running) return
            val bb = ByteBuffer.wrap(d); val psm = bb.short.toInt() and 0xFFFF; val hostRoom = bb.int
            val want = room()
            if (want != 0 && hostRoom != want) return
            connect(r.device, psm)
        }
        override fun onScanFailed(errorCode: Int) { scanning = false; set("scan failed (code $errorCode)") }
    }

    private fun connect(dev: BluetoothDevice, psm: Int) {
        val addr = dev.address
        if (conns.containsKey(addr) || !connecting.add(addr)) return
        thread(name = "kl-bt-connect", isDaemon = true) {
            try {
                val s = dev.createInsecureL2capChannel(psm)
                s.connect()
                Conn(addr, s).also { conns[addr] = it; it.startThreads() }
            } catch (e: Exception) { sink.onState(kind, "connect failed: ${e.message}") }
            finally { connecting.remove(addr); refreshState() }
        }
    }

    override fun send(to: String?, frame: ByteArray) {
        if (to != null) conns[to]?.offer(frame) else conns.values.forEach { it.offer(frame) }
    }

    private fun tearDown() {
        val a = adapter
        try { if (advertising) a?.bluetoothLeAdvertiser?.stopAdvertising(advCb) } catch (_: Exception) {}
        try { if (scanning) a?.bluetoothLeScanner?.stopScan(scanCb) } catch (_: Exception) {}
        advertising = false; scanning = false
        try { server?.close() } catch (_: Exception) {}
        server = null
        conns.values.toList().forEach { it.close() }
    }

    override fun stop() {
        tearDown()
        running = false
        set("off")
    }

    companion object {
        /** Kithe Link's own Bluetooth service id. */
        val SERVICE: UUID = UUID.fromString("6b1e0001-4b69-7468-654c-696e6b000001")
    }
}
