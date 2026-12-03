package com.metavitae.nightlifelab

import android.content.res.AssetManager
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Nightlife's ONE DOOR on the bar's Wi-Fi (MC's phone, port 8088). Founder Dec 2 2026: no TV sticks; the MC's phone casts;
 * a TV browser is the fallback "with the live feed of the match"; and "Every game not necessarily will need to be into NL
 * UI ... Just the way for it to get what it needs."
 *
 * Finding it: Nightlife calls out on UDP 47830 once a second: "NIGHTLIFE|<ip>|8088|<match id or ->".
 *
 * For TV browsers:
 *   GET /             the TV screen (tv.html)
 *   GET /state        what the TVs show now (JSON; the page asks every second)
 *   GET /live.mjpg    the live picture of the match (the game's feed, or this phone's screen)
 * For games (from any phone, any engine; plain HTTP):
 *   GET  /match       the live match: {"match":"m3","game":"marblation","label":"Match 2 of 4"} or {}
 *   POST /feed        the game's live picture: multipart/x-mixed-replace of JPEGs, each part with Content-Length,
 *                     on one long request (or POST /frame with one JPEG each). Several angles = the game switches
 *                     what it sends; Nightlife shows whatever arrives.
 *   POST /result      the end result JSON (same as Kithe Link 'X')
 *   POST /free        {"match":"m3","result":{...}} after the game's own celebration: free to go to the next match
 *   POST /join        {"game":"marblation","name":"Ana"} a player signed up
 * Founder Dec 2 2026: "We don't need to draw. We either use the spectators views or the players views (alternating them
 * to show different angles)." Each phone that can show the match says so (POST /cam every 3 s); Nightlife picks ONE phone on
 * air and turns round them every 6 s ("onAir" in /match); only that phone's pictures (header X-Phone) are shown.
 *   POST /cam         {"game":"marblation","phone":"Ana","match":"m3","moment":false}  ("moment":true = on air at once, 8 s)
 *   GET  /code?c=K7RM today's player code? {"ok":true,"until":"<next 06:00>"} or {"ok":false} (10 wrong tries a minute per phone)
 */
object LiveServer {
    const val PORT = 8088
    const val CALL_PORT = 47830

    interface Listener { fun result(json: String); fun free(json: String); fun join(json: String) }
    @Volatile var listener: Listener? = null

    @Volatile var state: String = "{}"
    @Volatile var match: String = "{}"
    @Volatile var code = ""                         // today's player code and when it runs out (set by the console page)
    @Volatile var codeUntil = ""
    private val wrong = ConcurrentHashMap<String, MutableList<Long>>()
    private class Cam(val game: String, val seen: Long)
    private val cams = ConcurrentHashMap<String, Cam>()
    private var onAirName = ""; private var onAirSince = 0L; private var holdUntil = 0L
    private const val TURN = 6000L; private const val ALIVE = 7000L; private const val MOMENT = 8000L

    /** the phone whose view is on the TVs now: one of the phones showing the live match, in turn every 6 s */
    fun onAir(): String { synchronized(cams) {
        val now = System.currentTimeMillis()
        cams.entries.removeIf { now - it.value.seen > ALIVE }
        val liveGame = try { org.json.JSONObject(match).optString("game") } catch (_: Exception) { "" }
        val names = cams.filter { liveGame.isEmpty() || it.value.game.isEmpty() || it.value.game == liveGame }.keys.sorted()
        if (names.isEmpty()) { onAirName = ""; return "" }
        if (onAirName in names && (now < holdUntil || now - onAirSince < TURN)) return onAirName
        onAirName = names[(names.indexOf(onAirName) + 1) % names.size]; onAirSince = now; holdUntil = 0L
        return onAirName
    } }
    /** games waiting for the MC (founder 12-03: at the bar, games start when the MC says so). POST /ready every 3 s. */
    private class Ready(val game: String, val phone: String, val players: String, val seen: Long)
    private val readies = ConcurrentHashMap<String, Ready>()
    fun ready(): org.json.JSONArray {
        val now = System.currentTimeMillis()
        readies.entries.removeIf { now - it.value.seen > ALIVE }
        val a = org.json.JSONArray()
        readies.values.sortedBy { it.game }.forEach { a.put(org.json.JSONObject().put("game", it.game).put("phone", it.phone).put("players", org.json.JSONArray(it.players))) }
        return a
    }
    /** a picture from this phone goes to the TVs? (a phone that doesn't say its name: yes, the one-phone way) */
    private fun allowed(phone: String?) = phone.isNullOrEmpty() || onAir().let { it.isEmpty() || it == phone }
    private fun withOnAir(json: String): String = try { org.json.JSONObject(json).put("onAir", onAir()).toString() } catch (_: Exception) { json }
    @Volatile var live = false                       // (no longer used: the live picture comes from the phones, Dec 2 2026)
    private val pollers = ConcurrentHashMap<String, Long>()
    @Volatile var streams = 0; private set
    @Volatile private var frame: ByteArray? = null
    @Volatile var gameFrameAt = 0L; private set      // last picture from a game's feed
    private var seq = 0L
    private val lock = Object()
    private var server: ServerSocket? = null

    fun viewers(): Int { val now = System.currentTimeMillis(); pollers.values.removeIf { now - it > 5000 }; return pollers.size }
    /** a game is sending its picture now */
    fun feed(): Boolean = System.currentTimeMillis() - gameFrameAt < 2500

    /** this phone's screen (LiveService): used only while no game is sending its own picture */
    fun screenFrame(jpeg: ByteArray) { if (!feed()) put(jpeg) }
    private fun gameFrame(jpeg: ByteArray) { gameFrameAt = System.currentTimeMillis(); put(jpeg) }
    private fun put(jpeg: ByteArray) { synchronized(lock) { frame = jpeg; seq++; lock.notifyAll() } }

    fun start(assets: AssetManager) {
        if (server != null) return
        val pool = Executors.newFixedThreadPool(16)
        val ss = try { ServerSocket(PORT) } catch (e: Exception) { Diary.note("door: port $PORT busy (${e.javaClass.simpleName})"); return }
        server = ss
        Thread({
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (_: Exception) { break }
                pool.execute { try { serve(s, assets) } catch (_: Exception) {} finally { try { s.close() } catch (_: Exception) {} } }
            }
        }, "nl-door").start()
        Thread({ callOut() }, "nl-call").start()
        Diary.note("door open at ${url()}")
    }

    fun url(): String = wifiIp()?.let { "http://$it:$PORT" } ?: ""

    private fun wifiIp(): String? = wifi()?.first?.hostAddress
    private fun wifi(): Pair<InetAddress, InetAddress?>? = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && it.name.startsWith("wlan") }
            .flatMap { it.interfaceAddresses }.firstOrNull { it.address is Inet4Address && it.address.isSiteLocalAddress }?.let { it.address to it.broadcast }
    } catch (_: Exception) { null }

    /** "here I am" on the bar's Wi-Fi, once a second */
    private fun callOut() {
        val sock = try { DatagramSocket().apply { broadcast = true } } catch (_: Exception) { return }
        while (server?.isClosed == false) {
            try {
                val w = wifi()
                if (w != null) {
                    val mid = try { org.json.JSONObject(match).optString("match", "-").ifEmpty { "-" } } catch (_: Exception) { "-" }
                    val b = "NIGHTLIFE|${w.first.hostAddress}|$PORT|$mid".toByteArray()
                    sock.send(DatagramPacket(b, b.size, w.second ?: InetAddress.getByName("255.255.255.255"), CALL_PORT))
                }
            } catch (_: Exception) {}
            Thread.sleep(1000)
        }
    }

    // ------------------------------------------------------------------ HTTP (tiny, enough for TVs and games)
    private class Req(val method: String, val path: String, val headers: Map<String, String>)

    private fun readLine(i: InputStream): String? {
        val b = ByteArrayOutputStream(); var c: Int
        while (true) { c = i.read(); if (c < 0) return if (b.size() == 0) null else b.toString("UTF-8"); if (c == '\n'.code) break; if (c != '\r'.code) b.write(c); if (b.size() > 8192) return null }
        return b.toString("UTF-8")
    }
    private fun readHead(i: InputStream): Map<String, String> {
        val h = HashMap<String, String>()
        while (true) { val l = readLine(i) ?: break; if (l.isEmpty()) break; val k = l.indexOf(':'); if (k > 0) h[l.substring(0, k).trim().lowercase()] = l.substring(k + 1).trim() }
        return h
    }
    private fun readN(i: InputStream, n: Int): ByteArray? {
        if (n < 0 || n > 4_000_000) return null
        val b = ByteArray(n); var o = 0
        while (o < n) { val r = i.read(b, o, n - o); if (r < 0) return null; o += r }
        return b
    }

    private fun serve(s: Socket, assets: AssetManager) {
        s.soTimeout = 15000
        val inp = s.getInputStream(); val out = s.getOutputStream()
        val first = readLine(inp) ?: return
        val parts = first.split(" "); if (parts.size < 2) return
        val q = Req(parts[0], parts[1].substringBefore("?"), readHead(inp))
        val query = parts[1].substringAfter("?", "")
        if (q.method == "POST") return post(q, s, inp, out)
        if (q.method != "GET") return reply(out, 405, "text/plain", "no".toByteArray())
        when (q.path) {
            "/state" -> { pollers[s.inetAddress.hostAddress ?: "?"] = System.currentTimeMillis(); reply(out, 200, "application/json", withOnAir(state).toByteArray()) }
            "/match" -> reply(out, 200, "application/json", withOnAir(match).toByteArray())
            "/code" -> {
                val who = s.inetAddress.hostAddress ?: "?"; val now = System.currentTimeMillis()
                val tries = wrong.getOrPut(who) { mutableListOf() }
                synchronized(tries) { tries.removeAll { now - it > 60_000 } }
                if (tries.size >= 10) return reply(out, 429, "application/json", """{"ok":false,"wait":true}""".toByteArray())
                val c = query.split("&").firstOrNull { it.startsWith("c=") }?.substring(2)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
                    ?.uppercase()?.filter { !it.isWhitespace() } ?: ""
                val ok = code.isNotEmpty() && c == code
                if (!ok) synchronized(tries) { tries.add(now) }
                reply(out, 200, "application/json", (if (ok) """{"ok":true,"until":"$codeUntil"}""" else """{"ok":false}""").toByteArray())
            }
            "/live.mjpg" -> stream(s, out)
            else -> {
                val name = if (q.path == "/" || q.path.isEmpty()) "tv.html" else q.path.trimStart('/')
                if (name.contains("..") || !(name == "tv.html" || name == "pixel.css" || name == "pixel.js" || name.startsWith("fonts/")))
                    return reply(out, 404, "text/plain", "not here".toByteArray())
                val bytes = try { assets.open("web/$name").use { it.readBytes() } } catch (_: Exception) { return reply(out, 404, "text/plain", "not here".toByteArray()) }
                val type = when { name.endsWith(".html") -> "text/html; charset=utf-8"; name.endsWith(".css") -> "text/css"
                    name.endsWith(".js") -> "application/javascript"; name.endsWith(".ttf") -> "font/ttf"; else -> "application/octet-stream" }
                reply(out, 200, type, bytes)
            }
        }
    }

    /** "chunked" uploads (how Android's OkHttp, Flutter and most phone tools send a stream): undone into plain bytes */
    private class Chunked(private val src: InputStream) : InputStream() {
        private var left = 0; private var done = false
        private fun next(): Boolean {
            if (done) return false
            if (left == 0) {
                var l = readLine(src) ?: run { done = true; return false }
                if (l.isEmpty()) l = readLine(src) ?: run { done = true; return false }
                left = l.substringBefore(';').trim().toIntOrNull(16) ?: run { done = true; return false }
                if (left == 0) { done = true; return false }
            }
            return true
        }
        override fun read(): Int { if (!next()) return -1; val c = src.read(); if (c >= 0) left--; return c }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!next()) return -1
            val r = src.read(b, off, minOf(len, left)); if (r > 0) left -= r; return r
        }
    }
    private fun readAll(i: InputStream, max: Int = 4_000_000): ByteArray? {
        val o = ByteArrayOutputStream(); val b = ByteArray(16384)
        while (true) { val r = i.read(b); if (r < 0) break; o.write(b, 0, r); if (o.size() > max) return null }
        return o.toByteArray()
    }

    private fun post(q: Req, s: Socket, raw: InputStream, out: OutputStream) {
        val who = s.inetAddress.hostAddress ?: "?"
        val chunked = q.headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true
        val inp: InputStream = if (chunked) Chunked(raw) else raw
        /** the whole body: by Content-Length, or (chunked) to its end */
        fun body(): ByteArray? = if (chunked) readAll(inp) else readN(inp, q.headers["content-length"]?.toIntOrNull() ?: -1)
        if (q.headers["expect"]?.lowercase() == "100-continue") { out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); out.flush() }
        val phone = q.headers["x-phone"]?.trim()?.take(40)
        when (q.path) {
            "/feed" -> {                                     // one long request: JPEG after JPEG
                s.soTimeout = 10000
                Diary.note("door: live picture from $who${if (phone.isNullOrEmpty()) "" else " · $phone"}")
                var n = 0
                try {
                    pictures@ while (true) {
                        val h = HashMap<String, String>()
                        while (true) {                       // skip blank and boundary lines, read one picture's headers
                            val l = readLine(inp) ?: break@pictures
                            if (l.isEmpty()) { if (h.isNotEmpty()) break else continue }
                            val k = l.indexOf(':'); if (k > 0) h[l.substring(0, k).trim().lowercase()] = l.substring(k + 1).trim()
                        }
                        val len = h["content-length"]?.toIntOrNull() ?: continue
                        val pic = readN(inp, len) ?: break
                        if (allowed(h["x-phone"] ?: phone)) { gameFrame(pic); n++ }
                    }
                } catch (_: Exception) {}
                Diary.note("door: live picture from $who ended after $n pictures")
                reply(out, 200, "text/plain", "ok".toByteArray())
            }
            "/frame" -> { val b = body() ?: return reply(out, 411, "text/plain", "length".toByteArray()); if (allowed(phone)) gameFrame(b); reply(out, 200, "text/plain", "ok".toByteArray()) }
            "/cam" -> {
                val b = body() ?: return reply(out, 411, "text/plain", "length".toByteArray())
                val o = try { org.json.JSONObject(String(b, Charsets.UTF_8)) } catch (_: Exception) { return reply(out, 400, "text/plain", "not JSON".toByteArray()) }
                val name = o.optString("phone").trim().take(40); if (name.isEmpty()) return reply(out, 400, "text/plain", "phone?".toByteArray())
                val now = System.currentTimeMillis()
                if (cams.put(name, Cam(o.optString("game"), now)) == null) Diary.note("door: $name can show ${o.optString("game")}")
                if (o.optBoolean("moment")) synchronized(cams) { onAirName = name; onAirSince = now; holdUntil = now + MOMENT }
                reply(out, 200, "application/json", org.json.JSONObject().put("ok", true).put("onAir", onAir()).toString().toByteArray())
            }
            "/ready" -> {
                val b = body() ?: return reply(out, 411, "text/plain", "length".toByteArray())
                val o = try { org.json.JSONObject(String(b, Charsets.UTF_8)) } catch (_: Exception) { return reply(out, 400, "text/plain", "not JSON".toByteArray()) }
                val game = o.optString("game").trim().take(40); if (game.isEmpty()) return reply(out, 400, "text/plain", "game?".toByteArray())
                val players = (o.optJSONArray("players") ?: org.json.JSONArray()).toString().take(2000)
                if (readies.put(game, Ready(game, o.optString("phone").take(40), players, System.currentTimeMillis())) == null) Diary.note("door: $game is ready (${o.optString("phone")})")
                reply(out, 200, "application/json", org.json.JSONObject().put("ok", true).put("match", org.json.JSONObject(match)).toString().toByteArray())
            }
            "/result", "/free", "/join" -> {
                val b = body() ?: return reply(out, 411, "text/plain", "length".toByteArray())
                val json = String(b, Charsets.UTF_8)
                val ok = try { org.json.JSONObject(json); true } catch (_: Exception) { false }
                if (!ok) return reply(out, 400, "text/plain", "not JSON".toByteArray())
                Diary.note("door: ${q.path.trimStart('/')} from $who: ${json.take(160)}")
                when (q.path) { "/result" -> listener?.result(json); "/free" -> listener?.free(json); else -> listener?.join(json) }
                reply(out, 200, "application/json", "{\"ok\":true}".toByteArray())
            }
            else -> reply(out, 404, "text/plain", "not here".toByteArray())
        }
    }

    private fun reply(out: OutputStream, code: Int, type: String, body: ByteArray) {
        out.write(("HTTP/1.1 $code ${if (code == 200) "OK" else "No"}\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(body); out.flush()
    }

    /** the live picture as a multipart JPEG stream, until the browser leaves or no picture comes for 30 s */
    private fun stream(s: Socket, out: OutputStream) {
        out.write("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=nlframe\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        synchronized(lock) { streams++ }
        try {
            var last = -1L; var quietSince = System.currentTimeMillis()
            while (System.currentTimeMillis() - quietSince < 30_000) {
                val f = synchronized(lock) {
                    if (seq == last) lock.wait(1000)
                    if (seq == last) null else { last = seq; frame }
                }
                if (f == null) continue
                quietSince = System.currentTimeMillis()
                out.write("--nlframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.size}\r\n\r\n".toByteArray()); out.write(f); out.write("\r\n".toByteArray()); out.flush()
            }
        } catch (_: Exception) {
        } finally { synchronized(lock) { streams-- } }
    }
}
