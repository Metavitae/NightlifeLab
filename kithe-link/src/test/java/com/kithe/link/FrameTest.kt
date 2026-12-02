package com.kithe.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameTest {
    @Test fun roundTrip() {
        val f = Frame(Frame.DATA, 1234, -99L, byteArrayOf(1, 2, 3))
        assertEquals(f, Frame.decode(f.encode()))
    }
    @Test fun rejectsStrangers() {
        assertNull(Frame.decode(byteArrayOf(1, 2, 3)))
        assertNull(Frame.decode("hello world, not ours".toByteArray()))
    }
    @Test fun lengthLimitsPayload() {
        val b = Frame(Frame.HELLO, 1, 2, "abc".toByteArray()).encode() + byteArrayOf(9, 9, 9)
        assertEquals("abc", String(Frame.decode(b, b.size - 3)!!.payload))
    }
}
