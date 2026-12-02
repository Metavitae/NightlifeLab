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
 * - The MC's console is the HOST. The games' phones are GUESTS. (TVs are not on Kithe Link: the MC's phone is cast to a
 *   TV, or a TV's browser opens LiveServer's page. Founder Dec 2 2026: no TV sticks, route 3 + the browser.)
 * - The bar's Wi-Fi, and Bluetooth, which passed floors and walls in Link Lab, so a result still arrives off the Wi-Fi.
 * - A game's WATCH screen on this same phone sends its "free" notice (and its result) by an Android intent, not here.
 *
 * Messages (the app's own bytes inside Kithe Link's DATA frames):
 *   'X' id len json  a game's END RESULT   (game -> console; repeated every 0.4 s until 'Y' id comes back)
 *   'J' id len json  a player SIGNED UP     (game -> console; same repeat-until-confirmed)
 *   'Y' id           confirmed              (console -> game)
 */
object Net {
    interface Listener {
        fun result(json: String) {}
        fun join(json: String) {}
        fun peersChanged() {}
    }

    @Volatile var link: KitheLink? = null; private set
    @Volatile var listener: Listener? = null
    private val seen = ConcurrentHashMap.newKeySet<Long>()   // (peer, id) already counted: never twice

    fun startHost(c: Context) = start(c, Role.HOST, "Console · ${Build.MODEL}", setOf(LinkKind.VENUE_WIFI, LinkKind.BLUETOOTH))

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

    fun games() = link?.peers()?.filter { it.via != null }.orEmpty()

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
            }
        } catch (e: Exception) { Diary.note("bad message from ${nameOf(from)}: ${e.javaClass.simpleName}") }
    }

    private fun nameOf(id: Long) = link?.peers()?.firstOrNull { it.id == id }?.name ?: "?"
}
