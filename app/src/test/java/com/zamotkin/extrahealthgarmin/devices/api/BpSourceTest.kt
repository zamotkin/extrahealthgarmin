package com.zamotkin.extrahealthgarmin.devices.api

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the counts-only `toString` of [SourceReadResult.Success] (epic
 * tefal2garmin-gar R1, audit fix 2): the data-class default would print
 * every reading (systolic, diastolic, pulse) wherever the outcome is
 * interpolated into a log line or a failure detail - the same backstop
 * [com.zamotkin.extrahealthgarmin.data.UploadOutcome.BpUploaded] carries.
 * Equality is untouched: a `toString` override leaves equals/hashCode/copy
 * generated, so the assertEquals uses on Success in other tests are safe.
 */
class BpSourceTest {

    @Test
    fun `success toString prints counts not readings`() {
        val readings = listOf(
            BpReading(timestampEpochSec = 1_782_000_001L, systolic = 12345, diastolic = 6789, pulse = 67890),
            BpReading(
                timestampEpochSec = 1_782_000_002L,
                systolic = 24680,
                diastolic = 13570,
                pulse = 11223,
                userSlot = 2
            ),
        )
        val text = SourceReadResult.Success(readings, SourceCounters(uploaded = 1, waiting = 1)).toString()

        assertTrue(
            "the reading count must be printed: $text",
            Regex("\\b2\\b").containsMatchIn(text)
        )
        listOf(
            "12345", "6789", "67890", "24680", "13570", "11223",
            "1782000001", "1782000002",
            "systolic", "diastolic", "pulse", "BpReading",
        ).forEach { secret ->
            assertTrue(
                "Success.toString() must not print '$secret': $text",
                !text.contains(secret)
            )
        }
    }
}
