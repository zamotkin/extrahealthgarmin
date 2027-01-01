package com.zamotkin.extrahealthgarmin.omron.protocol

import kotlinx.coroutines.delay

/**
 * Drives the application-key registration flow of docs/omron-protocol.md §3.2
 * (bug tefal2garmin-20e): programs OUR 16-byte key into the monitor, so the
 * plain unlock of §3.3 succeeds afterwards.
 *
 * The monitor must be in transfer mode (display shows "-P-") and the caller
 * must have initialized the transport (notifications enabled) — the same
 * preconditions [OmronSession.readOut] has. Sequence per omblepy
 * `writeNewUnlockKey`:
 *
 * 1. program-mode retry loop: write `02 || (0x00 x 16)` (up to
 *    [OmronProtocol.UNLOCK_PROGRAM_MODE_MAX_ATTEMPTS] attempts, 1 s apart),
 *    success = `8200`;
 * 2. write `00 || key(16)`, success = `8000` — the device shows `[OK]`;
 * 3. one start/end transmission cycle ("seems to be necessary when the device
 *    has not been paired to any device" — omblepy comment);
 * 4. verify the plain unlock (`01 || key`) now answers `8100`.
 *
 * §3.2 was never observed on-device before (spec §10, task tefal2garmin-eew) —
 * the flow is driven exactly as sourced from omblepy, and the first live run
 * rides with the E2 experiment of bug tefal2garmin-20e.
 *
 * Pure JVM — no Android types.
 */
object OmronPairingSession {

    /**
     * Programs [key] into the device and verifies it unlocks. [programModeAttempts]
     * widens the spec §3.2 retry budget: the onboarding flow passes a larger
     * one, because the user reads the instruction, picks up the monitor and
     * holds its Bluetooth button WHILE the loop runs - 10 x 1 s is too tight
     * for that, ~30 attempts (~45 s) is comfortable. Throws
     * [OmronSessionException] on every failed step (the BLE layer folds it
     * onto `OmronBleResult.Failed`); a failed post-programming unlock throws
     * the typed [UnlockRejectedException] (`AuthFailed`).
     */
    suspend fun registerKey(
        transport: OmronTransport,
        key: ByteArray,
        programModeAttempts: Int = OmronProtocol.UNLOCK_PROGRAM_MODE_MAX_ATTEMPTS,
    ) {
        require(key.size == OmronProtocol.PAIRING_KEY_BYTES) {
            "pairing key must be ${OmronProtocol.PAIRING_KEY_BYTES} bytes, is ${key.size}"
        }
        enterProgramMode(transport, programModeAttempts)
        programKey(transport, key)
        startEndCycle(transport)
        verifyUnlock(transport, key)
    }

    /** Spec §3.2 step 3: retry loop until the answer is `8200`. */
    private suspend fun enterProgramMode(transport: OmronTransport, attempts: Int) {
        val request = UnlockCodec.programModeRequest()
        var last: UnlockCodec.Response? = null
        for (attempt in 0 until attempts) {
            if (attempt > 0) delay(OmronProtocol.UNLOCK_PROGRAM_MODE_RETRY_DELAY_MS)
            last = UnlockCodec.classify(transport.writeUnlock(request))
            if (last == UnlockCodec.Response.ProgramModeEntered) return
        }
        throw OmronSessionException(
            "program mode not entered after $attempts attempts " +
                "(last: $last) - put the monitor in transfer mode (-P-) and try again",
        )
    }

    /** Spec §3.2 step 4: `00 || key`, success = `8000` ([OK] on the display). */
    private suspend fun programKey(transport: OmronTransport, key: ByteArray) {
        val response = UnlockCodec.classify(transport.writeUnlock(UnlockCodec.programKey(key)))
        if (response != UnlockCodec.Response.KeyProgrammed) {
            throw OmronSessionException("key programming rejected: $response")
        }
    }

    /**
     * Spec §3.2 step 6: one start/end transmission cycle. The end response
     * carries no status byte on the real device (see OmronSession step 6) —
     * only an explicit nonzero status fails.
     */
    private suspend fun startEndCycle(transport: OmronTransport) {
        val start = transport.writeCommand(SessionFrameCodec.SESSION_START_FRAME)
        if (start.type != OmronProtocol.RESP_SESSION_START) {
            throw OmronSessionException("unexpected session start response: ${start.type.toString(16)}")
        }
        val end = transport.writeCommand(SessionFrameCodec.SESSION_END_FRAME)
        if (end.type != OmronProtocol.RESP_SESSION_END) {
            throw OmronSessionException("unexpected session end response: ${end.type.toString(16)}")
        }
        if (end.status != null && end.status != 0) {
            throw OmronSessionException("device reported end-status ${end.status}")
        }
    }

    /** Spec §3.3 verification: the plain unlock must now answer `8100`. */
    private suspend fun verifyUnlock(transport: OmronTransport, key: ByteArray) {
        val response = UnlockCodec.classify(transport.writeUnlock(UnlockCodec.unlock(key)))
        if (response != UnlockCodec.Response.Unlocked) {
            throw UnlockRejectedException("unlock verification after programming failed: $response")
        }
    }
}
