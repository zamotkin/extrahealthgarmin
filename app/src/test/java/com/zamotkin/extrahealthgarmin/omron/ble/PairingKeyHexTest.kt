package com.zamotkin.extrahealthgarmin.omron.ble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Tests for [PairingKeyHex] — the 32-hex-character form of the 16-byte
 * pairing key (bug tefal2garmin-20e).
 */
class PairingKeyHexTest {

    @Test
    fun `parses 32 lowercase hex chars`() {
        val key = PairingKeyHex.parse("00112233445566778899aabbccddeeff")
        assertArrayEquals(
            byteArrayOf(
                0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77.toByte(),
                0x88.toByte(), 0x99.toByte(), 0xaa.toByte(), 0xbb.toByte(),
                0xcc.toByte(), 0xdd.toByte(), 0xee.toByte(), 0xff.toByte(),
            ),
            key,
        )
    }

    @Test
    fun `uppercase and surrounding whitespace tolerated`() {
        val key = PairingKeyHex.parse("  00112233445566778899AABBCCDDEEFF\n")
        assertArrayEquals(PairingKeyHex.parse("00112233445566778899aabbccddeeff"), key)
    }

    @Test
    fun `round trips through format`() {
        val key = ByteArray(16) { (it * 7 + 3).toByte() }
        assertEquals(key.size * 2, PairingKeyHex.format(key).length)
        assertArrayEquals(key, PairingKeyHex.parse(PairingKeyHex.format(key)))
    }

    @Test
    fun `wrong length is null`() {
        assertNull(PairingKeyHex.parse("0011"))                    // too short
        assertNull(PairingKeyHex.parse("00112233445566778899aabbccddeeff00")) // too long
        assertNull(PairingKeyHex.parse(""))
    }

    @Test
    fun `non hex characters are null`() {
        assertNull(PairingKeyHex.parse("00112233445566778899aabbccddeefg"))
        assertNull(PairingKeyHex.parse("00 12233445566778899aabbccddeeff")) // inner space
    }
}
