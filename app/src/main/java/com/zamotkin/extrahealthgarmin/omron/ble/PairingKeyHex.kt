package com.zamotkin.extrahealthgarmin.omron.ble

import com.zamotkin.extrahealthgarmin.omron.protocol.OmronProtocol

/**
 * Hex (de)serialization of the 16-byte Omron pairing key (bug
 * tefal2garmin-20e): the format the key-import entry accepts and the export
 * tooling prints - 32 hex characters, the same convention omblepy's
 * `pairingKey` string uses. Pure JVM.
 */
object PairingKeyHex {

    /**
     * Parses [hex] into the [OmronProtocol.PAIRING_KEY_BYTES]-byte key:
     * exactly 32 hex characters (case-insensitive, surrounding whitespace
     * tolerated), or null - never an exception, so the UI can treat every
     * malformed input alike.
     */
    fun parse(hex: String): ByteArray? {
        val cleaned = hex.trim()
        if (cleaned.length != OmronProtocol.PAIRING_KEY_BYTES * 2) return null
        return ByteArray(OmronProtocol.PAIRING_KEY_BYTES) { i ->
            val byte = cleaned.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
            byte.toByte()
        }
    }

    /** Formats [key] as 32 lowercase hex characters. */
    fun format(key: ByteArray): String = key.joinToString("") { "%02x".format(it) }
}
