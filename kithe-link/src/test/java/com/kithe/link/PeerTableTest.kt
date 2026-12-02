package com.kithe.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PeerTableTest {
    private val order = listOf(LinkKind.ANCHOR, LinkKind.VENUE_WIFI, LinkKind.BLUETOOTH)

    @Test fun picksFirstAliveInOrder() {
        val t = PeerTable(aliveMs = 1000)
        t.heard(7, LinkKind.BLUETOOTH, "b", 0)
        t.heard(7, LinkKind.VENUE_WIFI, "v", 0)
        val ch = t.sweep(10, order)
        assertEquals(LinkKind.VENUE_WIFI, ch.single().new)
    }

    @Test fun fallsBackThenClimbsBack() {
        val t = PeerTable(aliveMs = 1000)
        t.heard(7, LinkKind.ANCHOR, "a", 0); t.heard(7, LinkKind.BLUETOOTH, "b", 0)
        t.sweep(0, order)
        assertEquals(LinkKind.ANCHOR, t.peers[7]!!.via)
        t.heard(7, LinkKind.BLUETOOTH, "b", 1500)          // anchor went quiet, Bluetooth still talking
        val down = t.sweep(1600, order).single()
        assertEquals(LinkKind.ANCHOR, down.old); assertEquals(LinkKind.BLUETOOTH, down.new)
        t.heard(7, LinkKind.ANCHOR, "a", 2000)              // anchor is back
        val up = t.sweep(2000, order).single()
        assertEquals(LinkKind.BLUETOOTH, up.old); assertEquals(LinkKind.ANCHOR, up.new)
    }

    @Test fun lostAndForgotten() {
        val t = PeerTable(aliveMs = 1000, forgetMs = 5000)
        t.heard(7, LinkKind.VENUE_WIFI, "v", 0); t.sweep(0, order)
        assertNull(t.sweep(2000, order).single().new)
        t.sweep(6000, order)
        assertEquals(0, t.peers.size)
    }
}
