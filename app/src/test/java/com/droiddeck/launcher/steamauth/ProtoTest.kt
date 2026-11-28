package com.droiddeck.launcher.steamauth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

/** Audit A14: protobuf lengths and response sizes are bounded. */
class ProtoTest {
    @Test fun lengthDelimitedFieldsRoundTrip() {
        val bytes = ProtoWriter().bytes(2, byteArrayOf(1, 2, 3)).toByteArray()
        assertArrayEquals(byteArrayOf(1, 2, 3), ProtoMessage.parse(bytes).bytes(2))
    }

    @Test fun lengthsPastTheMessageAreRejected() {
        // field 2, wire type 2, length 5 with only one byte left
        assertThrows(IllegalArgumentException::class.java) { ProtoMessage.parse(byteArrayOf(0x12, 5, 1)) }
    }

    @Test fun sixtyFourBitLengthsDoNotWrapAround() {
        // length 2^32 + 1: narrowing to Int first would read it as 1 and accept it
        val len = byteArrayOf(0x81.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x10)
        assertThrows(IllegalArgumentException::class.java) { ProtoMessage.parse(byteArrayOf(0x12) + len + byteArrayOf(7)) }
    }

    @Test fun responsesAreBounded() {
        assertEquals(20_000, SteamAuthApi.readBounded(ByteArrayInputStream(ByteArray(20_000))).size)
        assertThrows(IOException::class.java) { SteamAuthApi.readBounded(ByteArrayInputStream(ByteArray(20_000)), max = 10_000) }
        assertEquals(SteamAuthApi.MAX_RESPONSE_BYTES, SteamAuthApi.readBounded(ByteArrayInputStream(ByteArray(SteamAuthApi.MAX_RESPONSE_BYTES))).size)
    }
}
