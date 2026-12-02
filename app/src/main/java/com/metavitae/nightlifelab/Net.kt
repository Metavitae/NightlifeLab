package com.metavitae.nightlifelab

import android.content.Context
import android.os.Build
import android.util.Log
import com.kithe.link.KitheLink
import com.kithe.link.LinkKind
import com.kithe.link.Role
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Nightlife's connections, all through Kithe Link (CC's call, founder Dec 2 2026: "join all of the communicating forces ...
 * the best and simpler way possible"):
 * - The MC's console is the HOST. TV devices and the games' phones are GUESTS.
 * - Everything rides the bar's Wi-Fi when there is one (TV sticks only have Wi-Fi). Phones also keep Bluetooth, which
 *   passed floors and walls in Link Lab, so a game's result still arrives if a phone is off the Wi-Fi.
 *
 * Messages (the app's own bytes inside Kithe Link's DATA frames):
 *   'X' id len json  a game's END RESULT   (game -> console; repeated every 0.4 s until 'Y' id comes back)
 *   'J' id len json  a player SIGNED UP     (game -> console; same repeat-until-confirmed)
 *   'Y' id           confirmed              (console -> game)
 *   'T' len json     what the TVs show      (console -> every TV, every second; the newest simply replaces the last)
 */
object Net {
    interface Listener {
        fun result(json: String) {}
        fun join(json: String) {}
        fun tvState(json: String) {}
        fun peersChanged() {}
    }

    @Volatile var link: KitheLink? = null; private set
    @Volatile var listener: Listener? = null
    private val seen = ConcurrentHashMap.newKeySet<Long>()   // (peer, id) already counted: never twice

    fun startHost(c: Context) = start(c, Role.HOST, "Console · ${Build.MODEL}", setOf(LinkKind.VENUE_WIFI, LinkKind.BLUETOOTH))
    fun startTv(c: Context) = start(c, Role.GUEST, "TV · ${Build.MODEL}", setOf(LinkKind.VENUE_WIFI))

    private fun start(c: Context, role: Role, name: String, kinds: Set<LinkKind>) {
        if (link != null) return
        val l = KitheLink(c.applicationContext, role, name, kinds, listener = object : KitheLink.Listener {
            override fun onMessage(from: Long, via: LinkKind, payload: ByteArray) = message(from, payload)
            override fun onPeerVia(peer: Long, name: String, old: LinkKind?, new: LinkKind?) {
                Diary.note("link: $name ${old?.code ?: "-"} -> ${new?.code ?: "lost"}"); listener?.peersChanged()
            }
            override fun onEvent(kind: LinkKind?, text: String) { Log.i("Nightlife", "${kind?.code ?: ""} $text") }
        })
        link = l; l.start()
        Diary.note("link started as ${role.name.lowercase()} · $name · ${kinds.joinToString(" ") { it.title }}")
    }

    fun stop() { link?.stop(); link = null }

    /** console -> every TV device (peers whose name starts with "TV") */
    fun sendTv(json: String) {
        val l = link ?: return
        val b = json.toByteArray()
        val f = ByteBuffer.allocate(5 + b.size).put('T'.code.toByte()).putInt(b.size).put(b).array()
        for (p in l.peers()) if (p.name.startsWith("TV") && p.via != null) l.send(f, to = p.id)
    }

    fun tvs() = link?.peers()?.filter { it.name.startsWith("TV") && it.via != null }.orEmpty()
    fun games() = link?.peers()?.filter { !it.name.startsWith("TV") && it.via != null }.orEmpty()

    private fun message(from: Long, p: ByteArray) {
        if (p.isEmpty()) return
        val bb = ByteBuffer.wrap(p)
        try {
            when (p[0].toInt().toChar()) {
                'X', 'J' -> {
                    val kind = p[0].toInt().toChar(); bb.get(); val id = bb.int; val n = bb.int
                    val json = String(p, 9, minOf(n, p.size - 9))
                    link?.send(ByteBuffer.allocate(5).put('Y'.code.toByte()).putInt(id).array(), to = from)   // confirm every time
                    if (!seen.add(from * 31 + id)) return                                                     // already counted
                    Diary.note("${if (kind == 'X') "RESULT" else "JOIN"} from ${nameOf(from)}: ${json.take(160)}")
                    if (kind == 'X') listener?.result(json) else listener?.join(json)
                }
                'T' -> { bb.get(); val n = bb.int; listener?.tvState(String(p, 5, minOf(n, p.size - 5))) }
            }
        } catch (e: Exception) { Diary.note("bad message from ${nameOf(from)}: ${e.javaClass.simpleName}") }
    }

    private fun nameOf(id: Long) = link?.peers()?.firstOrNull { it.id == id }?.name ?: "?"
}
