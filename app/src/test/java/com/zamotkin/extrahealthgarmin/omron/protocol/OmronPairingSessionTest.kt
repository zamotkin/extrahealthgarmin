package com.zamotkin.extrahealthgarmin.omron.protocol

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Tests for [OmronPairingSession] over a scripted [OmronTransport] fake —
 * the spec §3.2 registration flow (bug tefal2garmin-20e): program-mode retry
 * loop, key programming, the start/end cycle omblepy requires after first
 * registration, and the unlock verification.
 */
class OmronPairingSessionTest {

    private val key = ByteArray(16) { 0x5A }

    /** Scriptable transport: each queued response is returned for the next write. */
    private class FakeTransport(
        val unlockResponses: ArrayDeque<ByteArray>,
        val commandResponses: ArrayDeque<SessionFrameCodec.ParsedFrame>,
    ) : OmronTransport {
        val unlockWrites = mutableListOf<ByteArray>()
        val commandWrites = mutableListOf<ByteArray>()

        override suspend fun writeUnlock(payload: ByteArray): ByteArray {
            unlockWrites.add(payload.copyOf())
            return unlockResponses.removeFirst()
        }

        override suspend fun writeCommand(frame: ByteArray): SessionFrameCodec.ParsedFrame {
            commandWrites.add(frame.copyOf())
            return commandResponses.removeFirst()
        }
    }

    /** Builds a valid response frame of the given type (CRC fixed), mirroring OmronSessionTest. */
    private fun respFrame(type: Int, data: ByteArray = ByteArray(0)): SessionFrameCodec.ParsedFrame {
        val frame = SessionFrameCodec.buildWriteCommand(0x0000, data)
        val copy = frame.copyOf()
        copy[1] = (type shr 8).toByte(); copy[2] = type.toByte()
        var xor = 0
        for (i in 0 until copy.size - 1) xor = xor xor (copy[i].toInt() and 0xFF)
        copy[copy.size - 1] = xor.toByte()
        return SessionFrameCodec.parseFrame(copy)
    }

    private fun unexpected() = byteArrayOf(0x81.toByte(), 0x04.toByte())
    private fun programModeOk() = byteArrayOf(0x82.toByte(), 0x00)
    private fun keyProgrammedOk() = byteArrayOf(0x80.toByte(), 0x00)
    private fun unlockedOk() = byteArrayOf(0x81.toByte(), 0x00)

    @Test
    fun `happy path enters program mode, programs key, cycles session, verifies unlock`() = runTest {
        val transport = FakeTransport(
            unlockResponses = ArrayDeque(listOf(programModeOk(), keyProgrammedOk(), unlockedOk())),
            commandResponses = ArrayDeque(
                listOf(
                    respFrame(OmronProtocol.RESP_SESSION_START),
                    respFrame(OmronProtocol.RESP_SESSION_END, byteArrayOf(0x00)),
                ),
            ),
        )

        OmronPairingSession.registerKey(transport, key)

        assertEquals(3, transport.unlockWrites.size)
        assertArrayEquals(UnlockCodec.programModeRequest(), transport.unlockWrites[0])
        assertArrayEquals(UnlockCodec.programKey(key), transport.unlockWrites[1])
        assertArrayEquals(UnlockCodec.unlock(key), transport.unlockWrites[2])
        assertEquals(2, transport.commandWrites.size)
        assertArrayEquals(SessionFrameCodec.SESSION_START_FRAME, transport.commandWrites[0])
        assertArrayEquals(SessionFrameCodec.SESSION_END_FRAME, transport.commandWrites[1])
    }

    @Test
    fun `program mode entered after retries`() = runTest {
        val transport = FakeTransport(
            unlockResponses = ArrayDeque(
                listOf(unexpected(), unexpected(), programModeOk(), keyProgrammedOk(), unlockedOk()),
            ),
            commandResponses = ArrayDeque(
                listOf(
                    respFrame(OmronProtocol.RESP_SESSION_START),
                    respFrame(OmronProtocol.RESP_SESSION_END, byteArrayOf(0x00)),
                ),
            ),
        )

        OmronPairingSession.registerKey(transport, key)

        // two refused attempts, then the accepted one, then the key write and verify
        assertEquals(5, transport.unlockWrites.size)
        assertArrayEquals(UnlockCodec.programModeRequest(), transport.unlockWrites[0])
        assertArrayEquals(UnlockCodec.programModeRequest(), transport.unlockWrites[1])
        assertArrayEquals(UnlockCodec.programModeRequest(), transport.unlockWrites[2])
    }

    @Test
    fun `program mode never entered fails with transfer mode guidance`() = runTest {
        val transport = FakeTransport(
            unlockResponses = ArrayDeque(List(OmronProtocol.UNLOCK_PROGRAM_MODE_MAX_ATTEMPTS) { unexpected() }),
            commandResponses = ArrayDeque(),
        )

        try {
            OmronPairingSession.registerKey(transport, key)
            fail("expected OmronSessionException when program mode is never entered")
        } catch (e: OmronSessionException) {
            assertTrue(e.message!!, e.message!!.contains("-P-"))
        }
        assertEquals(OmronProtocol.UNLOCK_PROGRAM_MODE_MAX_ATTEMPTS, transport.unlockWrites.size)
        transport.unlockWrites.forEach { assertArrayEquals(UnlockCodec.programModeRequest(), it) }
    }

    @Test
    fun `wider program mode budget spans the onboarding window`() = runTest {
        // Bug tefal2garmin-20e: the onboarding pass gives the user ~45 s to
        // hold the monitor's button - the budget is a parameter and the loop
        // honors it (the spec's default 10 stays untouched).
        val transport = FakeTransport(
            unlockResponses = ArrayDeque(List(30) { unexpected() }),
            commandResponses = ArrayDeque(),
        )

        try {
            OmronPairingSession.registerKey(transport, key, programModeAttempts = 30)
            fail("expected OmronSessionException when the wide budget also exhausts")
        } catch (e: OmronSessionException) {
            assertTrue(e.message!!, e.message!!.contains("after 30 attempts"))
        }
        assertEquals(30, transport.unlockWrites.size)
    }

    @Test
    fun `key programming rejected fails`() = runTest {
        val transport = FakeTransport(
            unlockResponses = ArrayDeque(listOf(programModeOk(), unexpected())),
            commandResponses = ArrayDeque(),
        )

        try {
            OmronPairingSession.registerKey(transport, key)
            fail("expected OmronSessionException when the key write is rejected")
        } catch (e: OmronSessionException) {
            assertTrue(e.message!!, e.message!!.contains("key programming rejected"))
        }
    }

    @Test
    fun `unlock verification failure is a typed UnlockRejectedException`() = runTest {
        val transport = FakeTransport(
            unlockResponses = ArrayDeque(listOf(programModeOk(), keyProgrammedOk(), unexpected())),
            commandResponses = ArrayDeque(
                listOf(
                    respFrame(OmronProtocol.RESP_SESSION_START),
                    respFrame(OmronProtocol.RESP_SESSION_END, byteArrayOf(0x00)),
                ),
            ),
        )

        try {
            OmronPairingSession.registerKey(transport, key)
            fail("expected UnlockRejectedException when the post-programming unlock fails")
        } catch (e: UnlockRejectedException) {
            // expected — the BLE layer maps it onto AuthFailed
        }
    }

    @Test
    fun `session start rejection during the pairing cycle fails`() = runTest {
        val transport = FakeTransport(
            unlockResponses = ArrayDeque(listOf(programModeOk(), keyProgrammedOk())),
            commandResponses = ArrayDeque(listOf(respFrame(OmronProtocol.RESP_READ))),
        )

        try {
            OmronPairingSession.registerKey(transport, key)
            fail("expected OmronSessionException when the pairing session start is refused")
        } catch (e: OmronSessionException) {
            assertTrue(e.message!!, e.message!!.contains("session start"))
        }
    }

    @Test
    fun `wrong key length rejected before any write`() = runTest {
        val transport = FakeTransport(unlockResponses = ArrayDeque(), commandResponses = ArrayDeque())
        try {
            OmronPairingSession.registerKey(transport, ByteArray(15))
            fail("expected IllegalArgumentException for 15-byte key")
        } catch (e: IllegalArgumentException) {
            // expected — same guard as UnlockCodec
        }
        assertEquals(0, transport.unlockWrites.size)
    }
}
