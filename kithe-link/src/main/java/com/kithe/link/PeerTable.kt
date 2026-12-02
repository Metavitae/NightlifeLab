package com.kithe.link

/**
 * Who we can hear, and on which links. Pure logic (no Android), so it is checked on the computer.
 * A link to a peer is ALIVE while we heard that peer on it within [aliveMs]. The link we use for a peer
 * ("via") is the first alive one in the order: when it dies we fall back by ourselves, and when a better
 * one comes alive again we climb back by ourselves.
 */
class PeerTable(private val aliveMs: Long = 1500, private val forgetMs: Long = 30_000) {
    class Route(var addr: String, var lastHeard: Long)
    class Peer(val id: Long) {
        var name = ""; var role = ""
        val routes = linkedMapOf<LinkKind, Route>()
        var via: LinkKind? = null
        var lastHeard = 0L
    }
    data class Change(val peer: Peer, val old: LinkKind?, val new: LinkKind?)

    val peers = linkedMapOf<Long, Peer>()

    @Synchronized fun heard(id: Long, kind: LinkKind, addr: String, now: Long, name: String? = null, role: String? = null): Peer {
        val p = peers.getOrPut(id) { Peer(id) }
        val r = p.routes[kind]
        if (r == null) p.routes[kind] = Route(addr, now) else { r.addr = addr; r.lastHeard = now }
        p.lastHeard = now
        if (name != null) p.name = name
        if (role != null) p.role = role
        return p
    }

    fun alive(p: Peer, kind: LinkKind, now: Long) = p.routes[kind]?.let { now - it.lastHeard <= aliveMs } == true
    fun aliveKinds(p: Peer, now: Long) = p.routes.keys.filter { alive(p, it, now) }
    fun best(p: Peer, order: List<LinkKind>, now: Long): LinkKind? = order.firstOrNull { alive(p, it, now) }

    /** Recomputes each peer's link; returns every change (fall back, climb back, lost, found). */
    @Synchronized fun sweep(now: Long, order: List<LinkKind>): List<Change> {
        val out = mutableListOf<Change>()
        val gone = mutableListOf<Long>()
        for (p in peers.values) {
            val b = best(p, order, now)
            if (b != p.via) { out += Change(p, p.via, b); p.via = b }
            if (b == null && now - p.lastHeard > forgetMs) gone += p.id
        }
        gone.forEach { peers.remove(it) }
        return out
    }

    @Synchronized fun snapshot(): List<Peer> = peers.values.toList()
    @Synchronized fun route(id: Long, kind: LinkKind): String? = peers[id]?.routes?.get(kind)?.addr
    @Synchronized fun clear() = peers.clear()
}
