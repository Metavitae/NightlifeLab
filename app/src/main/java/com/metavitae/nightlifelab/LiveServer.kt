package com.metavitae.nightlifelab

import android.content.res.AssetManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The TV page, for TVs that only have a web browser (founder Dec 2 2026: "the web browser as a fallout way, with the live
 * feed of the match included"). The MC's phone serves it on the bar's Wi-Fi, port 8088:
 *   /            the TV screen (tv.html: next up, winners, lineup, the NEXT banner)
 *   /state       what the TVs show now (JSON, the page asks every second)
 *   /live.mjpg   the live picture of the match: this phone's screen while the game's WATCH screen is on it
 *                (a plain picture stream every browser shows, no player or app needed)
 */
object LiveServer {
    const val PORT = 8088
    @Volatile var state: String = "{}"
    @Volatile var live = false                       // the screen picture is being captured (LiveService)
    private val pollers = ConcurrentHashMap<String, Long>()   // browsers that asked for /state lately
    @Volatile var streams = 0; private set           // browsers taking the live picture now
    @Volatile private var frame: ByteArray? = null
    private var seq = 0L
    private val lock = Object()
    private var server: ServerSocket? = null

    fun viewers(): Int { val now = System.currentTimeMillis(); pollers.values.removeIf { now - it > 5000 }; return pollers.size }

    /** a new JPEG of the screen (from LiveService) */
    fun frame(jpeg: ByteArray) { synchronized(lock) { frame = jpeg; seq++; lock.notifyAll() } }

    fun start(assets: AssetManager) {
        if (server != null) return
        val pool = Executors.newFixedThreadPool(12)
        val ss = try { ServerSocket(PORT) } catch (e: Exception) { Diary.note("TV page: port $PORT busy (${e.javaClass.simpleName})"); return }
        server = ss
        Thread({
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (_: Exception) { break }
                pool.execute { try { serve(s, assets) } catch (_: Exception) {} finally { try { s.close() } catch (_: Exception) {} } }
            }
        }, "tv-page").start()
        Diary.note("TV page ready at ${url()}")
    }

    fun url(): String = wifiIp()?.let { "http://$it:$PORT" } ?: ""

    private fun wifiIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && it.name.startsWith("wlan") }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Exception) { null }

    private fun serve(s: Socket, assets: AssetManager) {
        s.soTimeout = 15000
        val r = BufferedReader(InputStreamReader(s.getInputStream()))
        val line = r.readLine() ?: return
        while (true) { val h = r.readLine() ?: break; if (h.isEmpty()) break }
        val parts = line.split(" ")
        if (parts.size < 2 || parts[0] != "GET") return reply(s.getOutputStream(), 405, "text/plain", "no".toByteArray())
        val path = parts[1].substringBefore("?")
        val out = s.getOutputStream()
        when {
            path == "/state" -> { pollers[s.inetAddress.hostAddress ?: "?"] = System.currentTimeMillis(); reply(out, 200, "application/json", state.toByteArray()) }
            path == "/live.mjpg" -> stream(s, out)
            else -> {
                val name = if (path == "/" || path.isEmpty()) "tv.html" else path.trimStart('/')
                if (name.contains("..") || !(name == "tv.html" || name == "pixel.css" || name == "pixel.js" || name.startsWith("fonts/")))
                    return reply(out, 404, "text/plain", "not here".toByteArray())
                val bytes = try { assets.open("web/$name").use { it.readBytes() } } catch (_: Exception) { return reply(out, 404, "text/plain", "not here".toByteArray()) }
                val type = when { name.endsWith(".html") -> "text/html; charset=utf-8"; name.endsWith(".css") -> "text/css"
                    name.endsWith(".js") -> "application/javascript"; name.endsWith(".ttf") -> "font/ttf"; else -> "application/octet-stream" }
                reply(out, 200, type, bytes)
            }
        }
    }

    private fun reply(out: OutputStream, code: Int, type: String, body: ByteArray) {
        out.write(("HTTP/1.1 $code ${if (code == 200) "OK" else "No"}\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(body); out.flush()
    }

    /** the live picture as a multipart JPEG stream, until the browser leaves or the picture stops */
    private fun stream(s: Socket, out: OutputStream) {
        out.write("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=nlframe\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        synchronized(lock) { streams++ }
        Diary.note("TV page: live picture to ${s.inetAddress.hostAddress} (${streams} watching)")
        try {
            var last = -1L
            while (live) {
                val f = synchronized(lock) {
                    if (seq == last) lock.wait(1000)
                    if (seq == last) null else { last = seq; frame }
                } ?: continue
                out.write("--nlframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.size}\r\n\r\n".toByteArray()); out.write(f); out.write("\r\n".toByteArray()); out.flush()
            }
        } catch (_: Exception) {
        } finally { synchronized(lock) { streams-- } }
    }
}
