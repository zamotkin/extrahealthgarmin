package com.zamotkin.extrahealthgarmin.health

import androidx.work.ListenableWorker
import com.zamotkin.extrahealthgarmin.data.UploadOutcome
import com.zamotkin.extrahealthgarmin.devices.SourceReadOutcome
import com.zamotkin.extrahealthgarmin.devices.SourceRegistry
import com.zamotkin.extrahealthgarmin.devices.api.SourceReadResult
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.ble1810.Ble1810BpSourceType
import com.zamotkin.extrahealthgarmin.devices.healthconnect.HealthConnectBpSourceType
import com.zamotkin.extrahealthgarmin.devices.omron.OmronBleSourceType
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pins [BleBpSyncWorker]'s outcome mapping (epic tefal2garmin-w48, task
 * w48.1) on the plain JVM: the worker runs the injected background pass
 * exactly once and maps every outcome the real [BleBpBackgroundSync] pass
 * can produce onto WorkManager SUCCESS - a quiet skip (the monitor not
 * advertising) and a terminal pairing-key rejection are both "nothing to
 * retry" outcomes, not failures, exactly like the periodic [SyncWorker]'s
 * BLE phase. An exception escaping the pass is logged and swallowed too: a
 * BP problem never fails or retries this worker; only cancellation
 * propagates (the WorkManager contract).
 *
 * Harness notes: the pass runs against the REAL [BleBpBackgroundSync]
 * with canned read outcomes (the Measurements-tab harness conventions -
 * see BleBpBackgroundSyncTest), so the outcome policies exercised here
 * are the production ones, not reimplementations. The mapping itself is
 * the companion-level [BleBpSyncWorker.runPass] seam (the SyncWorkerTest
 * split): constructing the worker needs WorkManager's test harness,
 * unavailable on the current JDK (see app/build.gradle).
 */
class BleBpSyncWorkerTest {

    // ------------------------------------------------------------------ //
    //  Harness                                                           //
    // ------------------------------------------------------------------ //

    /** The production registry: Omron + 0x1810 (BLE) and Health Connect (singleton). */
    private val registry = SourceRegistry(
        listOf(OmronBleSourceType, Ble1810BpSourceType, HealthConnectBpSourceType)
    )

    /** What the loader seam answers; tests stage their rows here. */
    private var rows: List<ConnectedSource> = emptyList()

    /** Canned read outcomes per source id. */
    private val outcomes = mutableMapOf<String, SourceReadOutcome>()

    /** Source ids whose read seam throws instead of answering. */
    private val throwing = mutableSetOf<String>()

    /** Ids of the sources the pass read, in pass order. */
    private val readCalls = mutableListOf<String>()

    /** Slots the pass uploaded, in pass order. */
    private val uploadSlots = mutableListOf<Int>()

    private fun newPass() = BleBpBackgroundSync(
        sources = { rows },
        registry = registry,
        readSource = { source ->
            readCalls += source.id
            if (source.id in throwing) {
                throw RuntimeException("seam blew up for '${source.id}'")
            }
            outcomes[source.id]
                ?: SourceReadOutcome(SourceReadResult.Failed("no canned outcome for '${source.id}'"))
        },
        upload = { userSlot ->
            uploadSlots += userSlot
            UploadOutcome.NotNeeded
        },
    )

    private fun watchedOmronRow() = ConnectedSource(
        id = "omron",
        sourceTypeId = "omron-ble",
        name = "OMRON M7",
        address = "AA:BB:CC:DD:EE:FF",
        userSlot = 1,
        syncMode = SyncMode.CURRENT,
        autoSync = true,
        createdAt = 1L,
    )

    // ------------------------------------------------------------------ //
    //  The pass runs once and every quiet outcome is a success           //
    // ------------------------------------------------------------------ //

    @Test
    fun `runs the injected pass exactly once and succeeds on a quiet skip`() = runTest {
        rows = listOf(watchedOmronRow())
        outcomes["omron"] = SourceReadOutcome(SourceReadResult.Timeout("monitor is asleep"))

        val result = BleBpSyncWorker.runPass { newPass().runPass() }

        assertEquals(listOf("omron"), readCalls)
        assertEquals(emptyList<Int>(), uploadSlots)
        assertEquals(ListenableWorker.Result.success(), result)
    }

    @Test
    fun `succeeds when the pass reports a rejected key`() = runTest {
        rows = listOf(watchedOmronRow())
        outcomes["omron"] = SourceReadOutcome(SourceReadResult.KeyRejected("wrong key"))

        val result = BleBpSyncWorker.runPass { newPass().runPass() }

        assertEquals(listOf("omron"), readCalls)
        assertEquals(emptyList<Int>(), uploadSlots)
        assertEquals(ListenableWorker.Result.success(), result)
    }

    @Test
    fun `an exception escaping the pass does not fail or retry the worker`() = runTest {
        rows = listOf(watchedOmronRow())
        throwing += "omron"

        val result = BleBpSyncWorker.runPass { newPass().runPass() }

        assertEquals(listOf("omron"), readCalls)
        assertEquals(ListenableWorker.Result.success(), result)
    }

    @Test
    fun `cancellation propagates instead of reporting success`() = runTest {
        try {
            BleBpSyncWorker.runPass { throw CancellationException("work cancelled") }
            fail("cancellation must reach WorkManager, not be swallowed into success")
        } catch (expected: CancellationException) {
            // The WorkManager contract: a cancelled worker does not "succeed".
        }
    }
}
