package com.zamotkin.extrahealthgarmin.omron.protocol

import com.zamotkin.extrahealthgarmin.omron.BloodPressureReading
import kotlinx.coroutines.delay

/**
 * Thrown when a session step fails (unlock rejected, unexpected response, device
 * end-status != 0). The BLE layer maps this onto OmronBleResult. Open for the
 * typed [UnlockRejectedException] subclass (task tefal2garmin-983).
 */
open class OmronSessionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The device rejected the application key at unlock (spec §3.3) — the key is
 * not registered on the device. Typed (task tefal2garmin-983) so the BLE layer
 * maps it onto OmronBleResult.AuthFailed without string-matching the message.
 */
class UnlockRejectedException(message: String) : OmronSessionException(message)

/**
 * Transport seam between the pure-JVM session logic and the Android BLE stack.
 * Implementations own: GATT serialization, 16-byte channel chunking (spec §4.5),
 * per-command retries and timeouts.
 */
interface OmronTransport {
    /** Writes a 17-byte payload to the unlock characteristic, returns the notify response. */
    suspend fun writeUnlock(payload: ByteArray): ByteArray

    /** Writes one command frame, returns the parsed response frame. */
    suspend fun writeCommand(frame: ByteArray): SessionFrameCodec.ParsedFrame
}

/**
 * Drives the complete EEPROM readout per docs/omron-protocol.md §3-§5:
 *
 * unlock -> session start -> read unread-info section @0x0010 -> ring-buffer record reads
 * -> unread-counter reset -> write-back @0x0054 -> session end (dataless 8f00 accepted; only an explicit nonzero status fails)
 *
 * The default pass reads only the unread window; `readFullRing = true` (see
 * [readOut]) reads the entire ring and skips the unread-counter reset.
 *
 * Time sync (spec §5.2) is deliberately NOT performed here — deferred to a later task.
 *
 * Pure JVM — no Android types.
 */
object OmronSession {

    // Section geometry lives in OmronProtocol (amend-the-spec-first contract).

    data class ReadOutResult(
        val readings: List<BloodPressureReading>,
        val skippedRecords: Int,
    )

    /**
     * Runs one EEPROM readout for [userSlot].
     *
     * Default (`readFullRing = false`): reads exactly the unread window
     * ([ReadPlanCalculator.planForUser]) and resets the unread counters, so
     * each measurement is transferred once.
     *
     * `readFullRing = true`: reads the ENTIRE ring of the user
     * ([ReadPlanCalculator.planFullRing], omblepy `getRecords(useUnreadCounter
     * = False)`) and SKIPS the unread-counter reset — future measurements stay
     * counted and ride with the next normal pass. This is the recovery path
     * after an app-side delete-all: the device counters are already reset, so
     * the stored history is reachable only through the whole ring (task
     * tefal2garmin-8rb). Everything else — unlock, session start, settings
     * read, chunked reads, session end — is identical.
     */
    suspend fun readOut(
        transport: OmronTransport,
        key: ByteArray,
        userSlot: Int,
        readFullRing: Boolean = false,
    ): ReadOutResult {
        require(userSlot == 1 || userSlot == 2) {
            "userSlot must be 1 or 2, is $userSlot — wrong slot would mix medical data between users"
        }
        val userIdx = userSlot - 1
        val calculator = ReadPlanCalculator()
        val recordDecoder = RecordDecoder()
        var sessionOpen = false
        var skipped = 0

        try {
            // 1. unlock with the application-level key (spec §3.3). Retried:
            // a fresh connection's link is not encrypted yet — the device's
            // SMP Security Request (fired by the RX-notification enables)
            // completes the encryption a moment later, and an unlock sent
            // before that is answered 0x8104 (see OmronProtocol unlock
            // constants; omblepy retries for the same window).
            unlockWithRetry(transport, key)

            // 2. session start (spec §4.1)
            val start = transport.writeCommand(SessionFrameCodec.SESSION_START_FRAME)
            if (start.type != OmronProtocol.RESP_SESSION_START) {
                throw OmronSessionException("unexpected session start response: ${start.type.toString(16)}")
            }
            sessionOpen = true

            // 3. unread-info section @0x0010 (spec §5.1)
            val settings = transport.writeCommand(
                SessionFrameCodec.buildReadCommand(
                    OmronProtocol.SETTINGS_READ_ADDRESS + OmronProtocol.UNREAD_SECTION_OFFSET,
                    OmronProtocol.UNREAD_SECTION_SIZE,
                ),
            )
            if (settings.type != OmronProtocol.RESP_READ || settings.data.size != OmronProtocol.UNREAD_SECTION_SIZE) {
                throw OmronSessionException("unexpected settings read response: type=${settings.type.toString(16)} bytes=${settings.data.size}")
            }

            // 4. ring-buffer record reads (spec §5.1): the unread window, or the
            // whole ring in full-history mode (the unread counters are ignored)
            val readCommands =
                if (readFullRing) listOf(calculator.planFullRing(userIdx))
                else calculator.planForUser(settings.data, userIdx)
            val readings = mutableListOf<BloodPressureReading>()
            for (command in readCommands) {
                val bytes = readContinuous(transport, command.address, command.size)
                for (offset in bytes.indices step OmronProtocol.RECORD_BYTE_SIZE) {
                    val record = bytes.copyOfRange(offset, offset + OmronProtocol.RECORD_BYTE_SIZE)
                    try {
                        val reading = recordDecoder.decode(record, userSlot)
                        if (reading != null) readings.add(reading) else skipped++
                    } catch (e: RecordFormatException) {
                        skipped++   // decision log #6: skip + log, never fatal
                    }
                }
            }

            // 5. unread-counter reset, written back @0x0054 (NOT 0x0010 — spec
            // discrepancy #7). SKIPPED in full-ring mode: the counters were not
            // consumed, so future measurements must stay counted.
            if (!readFullRing) {
                val reset = calculator.resetUnreadCounters(settings.data)
                val resetResponse = transport.writeCommand(
                    SessionFrameCodec.buildWriteCommand(
                        OmronProtocol.SETTINGS_WRITE_ADDRESS + OmronProtocol.UNREAD_SECTION_OFFSET,
                        reset,
                    ),
                )
                if (resetResponse.type != OmronProtocol.RESP_WRITE) {
                    throw OmronSessionException("unexpected unread-reset response: ${resetResponse.type.toString(16)}")
                }
            }

            // 6. session end + device status (spec §4.1). The real HEM-7361T-ALRU
            // answers 8f00 with count=0 - no status byte at all (btsnoop capture,
            // Pixel 8 Pro, 2026-10-24): a missing byte means success, only an
            // explicit nonzero status is an error.
            val end = transport.writeCommand(SessionFrameCodec.SESSION_END_FRAME)
            if (end.type != OmronProtocol.RESP_SESSION_END) {
                throw OmronSessionException("unexpected session end response: ${end.type.toString(16)}")
            }
            if (end.status != null && end.status != 0) {
                throw OmronSessionException("device reported end-status ${end.status}")
            }
            sessionOpen = false

            return ReadOutResult(readings, skipped)
        } catch (e: OmronSessionException) {
            throw e
        } catch (e: Exception) {
            throw OmronSessionException("session failed: ${e.message}", e)
        } finally {
            // never leave the device session open — a dangling session is the classic
            // cause of subsequent GATT 133 connection failures
            if (sessionOpen) {
                try {
                    transport.writeCommand(SessionFrameCodec.SESSION_END_FRAME)
                    // result ignored: the original exception carries the real failure
                } catch (ignored: Exception) {
                    // swallow: preserve the original failure
                }
            }
        }
    }

    /**
     * Spec §3.3 unlock with the encryption-window retry: each attempt writes
     * `01 || key`; success = [UnlockCodec.Response.Unlocked]. Exhausting
     * [OmronProtocol.UNLOCK_MAX_ATTEMPTS] means the key itself is rejected —
     * the typed [UnlockRejectedException] the BLE layer maps onto AuthFailed.
     */
    private suspend fun unlockWithRetry(transport: OmronTransport, key: ByteArray) {
        val payload = UnlockCodec.unlock(key)
        var last: UnlockCodec.Response? = null
        for (attempt in 0 until OmronProtocol.UNLOCK_MAX_ATTEMPTS) {
            if (attempt > 0) delay(OmronProtocol.UNLOCK_RETRY_DELAY_MS)
            last = UnlockCodec.classify(transport.writeUnlock(payload))
            if (last == UnlockCodec.Response.Unlocked) return
        }
        throw UnlockRejectedException("unlock rejected: $last — key not registered on device?")
    }

    /** Reads [size] bytes in READ_BLOCK_SIZE chunks, concatenating the payloads. */
    private suspend fun readContinuous(transport: OmronTransport, address: Int, size: Int): ByteArray {
        val out = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val block = minOf(OmronProtocol.READ_BLOCK_SIZE, size - offset)
            val response = transport.writeCommand(
                SessionFrameCodec.buildReadCommand(address + offset, block),
            )
            if (response.type != OmronProtocol.RESP_READ) {
                throw OmronSessionException("unexpected read response: ${response.type.toString(16)}")
            }
            response.data.copyInto(out, destinationOffset = offset)
            offset += block
        }
        return out
    }
}
