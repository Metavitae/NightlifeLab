package com.kithe.link

/**
 * The ways two Kithe phones can reach each other with no internet, in the founder's order
 * (Nightlife, 2026-11-17): 1 the MC/anchor phone's own network, 2 the venue's Wi-Fi, 3 Bluetooth.
 * Wi-Fi Direct is an extra being compared. [port] is the UDP port used by the Wi-Fi kinds.
 */
enum class LinkKind(val code: String, val title: String, val port: Int) {
    ANCHOR("1", "Anchor network", 47811),
    VENUE_WIFI("2", "Venue Wi-Fi", 47810),
    BLUETOOTH("3", "Bluetooth", 0),
    WIFI_DIRECT("WD", "Wi-Fi Direct", 47812);

    companion object {
        /** Founder's order, with Wi-Fi Direct (when switched on) ranked above Bluetooth because it is faster. */
        val DEFAULT_ORDER = listOf(ANCHOR, VENUE_WIFI, WIFI_DIRECT, BLUETOOTH)
        fun byCode(c: String): LinkKind? = values().firstOrNull { it.code.equals(c, true) || it.name.equals(c, true) }
    }
}

enum class Role { HOST, GUEST }
