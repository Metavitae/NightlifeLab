package com.kithe.link

import java.nio.ByteBuffer

/**
 * One message on any link. Header (15 bytes): 'K', version, type, room (int), sender id (long).
 * The room keeps two venues (or two hosts in one venue) from mixing: a guest locks onto the first host's room.
 */
data class Frame(val type: Int, val room: Int, val from: Long, val payload: ByteArray) {
    fun encode(): ByteArray = ByteBuffer.allocate(HEADER + payload.size)
        .put(MAGIC).put(VERSION).put(type.toByte()).putInt(room).putLong(from).put(payload).array()

    companion object {
        const val HEADER = 15
        const val MAGIC: Byte = 'K'.code.toByte()
        const val VERSION: Byte = 1
        const val HELLO = 1   // "I am here": payload = name|role
        const val CRED = 2    // host -> guests: how to join its own network: payload = kind|ssid|pass|security
        const val DATA = 3    // the app's own bytes
        const val BYE = 4     // leaving on purpose

        fun decode(b: ByteArray, len: Int = b.size): Frame? {
            if (len < HEADER || b[0] != MAGIC || b[1] != VERSION) return null
            val bb = ByteBuffer.wrap(b, 0, len)
            bb.position(2)
            val type = bb.get().toInt(); val room = bb.int; val from = bb.long
            return Frame(type, room, from, b.copyOfRange(HEADER, len))
        }
    }

    override fun equals(other: Any?) = other is Frame && type == other.type && room == other.room && from == other.from && payload.contentEquals(other.payload)
    override fun hashCode() = (type * 31 + room) * 31 + from.hashCode() * 31 + payload.contentHashCode()
}
