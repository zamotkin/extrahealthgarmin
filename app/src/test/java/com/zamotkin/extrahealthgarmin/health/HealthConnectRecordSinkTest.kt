package com.zamotkin.extrahealthgarmin.health

import android.os.RemoteException
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.response.InsertRecordsResponse
import androidx.health.connect.client.testing.FakeHealthConnectClient
import androidx.health.connect.client.time.TimeRangeFilter
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminHrvNight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Pins the Health Connect adapter of the reverse export's write path
 * (task tefal2garmin-reverse-export-l9k.2) against a controllable client:
 * one transaction per chunk, a refused chunk reported as `false` after the
 * earlier chunks stayed written, every failure but cancellation absorbed,
 * the skin-temperature feature gate never bypassed, and the granted set
 * narrowed to the reverse export's own writes.
 *
 * Harness note: `FakeHealthConnectClient` is `final` in connect-testing
 * 1.0.0-alpha04 (only its members are open), so [RecordingClient] delegates
 * to it instead of subclassing. Inserts it accepts still go through the real
 * fake, which is what lets a test read a stored chunk back.
 */
class HealthConnectRecordSinkTest {

    // ------------------------------------------------------------------ //
    //  insert                                                             //
    // ------------------------------------------------------------------ //

    @Test
    fun `insert_sends_each_chunk_in_its_own_transaction`() = runTest {
        val client = RecordingClient()
        val records = hrvRecords(2_500)

        assertTrue(HealthConnectRecordSink(client).insert(records))
        assertEquals(listOf(1_000, 1_000, 500), client.insertSizes)
        // Consecutive chunks in order: every record arrives exactly once.
        assertEquals(records, client.insertedRecords)
    }

    @Test
    fun `empty_insert_calls_nothing`() = runTest {
        val client = RecordingClient()

        assertTrue(HealthConnectRecordSink(client).insert(emptyList()))
        assertTrue(client.insertSizes.isEmpty())
    }

    @Test
    fun `refused_chunk_returns_false_and_keeps_earlier_chunks`() = runTest {
        val client = RecordingClient()
        client.refusedCall = 2
        client.failure = RemoteException("provider refused the chunk")

        val written = HealthConnectRecordSink(client).insert(hrvRecords(2_500))

        assertFalse(written)
        // The second chunk was tried and refused; the third was never sent.
        assertEquals(listOf(1_000, 1_000), client.insertSizes)
        // The first chunk was accepted before the refusal and stays written:
        // the fake holds exactly those records.
        assertEquals(1_000, client.storedHrvRecords().size)
    }

    @Test
    fun `invalid_record_exception_returns_false`() = runTest {
        listOf(
            IllegalArgumentException("invalid record"),
            SecurityException("permission revoked"),
            IllegalStateException("provider unavailable")
        ).forEach { failure ->
            val client = RecordingClient()
            client.refusedCall = 1
            client.failure = failure

            assertFalse(
                "a ${failure.javaClass.simpleName} must be absorbed",
                HealthConnectRecordSink(client).insert(hrvRecords(3))
            )
            assertEquals(listOf(3), client.insertSizes)
        }
    }

    @Test
    fun `cancellation_is_rethrown`() = runTest {
        val client = RecordingClient()
        client.refusedCall = 1
        client.failure = CancellationException("sync cancelled")

        val thrown = runCatching { HealthConnectRecordSink(client).insert(hrvRecords(3)) }.exceptionOrNull()

        // The very same exception, unwrapped: the caller sees its cancellation.
        assertTrue(thrown === client.failure)
    }

    // ------------------------------------------------------------------ //
    //  availability                                                       //
    // ------------------------------------------------------------------ //

    @Test
    fun `availability_is_true_without_a_feature`() = runTest {
        val status = FeatureStatus(HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE)
        val client = RecordingClient(featureStatus = status)

        ReverseMetric.entries.filter { !it.needsFeature }.forEach { metric ->
            assertTrue("$metric needs no feature", HealthConnectRecordSink(client).isMetricAvailable(metric))
        }
        // Not one feature call for the four metrics every provider stores.
        assertTrue(status.asked.isEmpty())
    }

    @Test
    fun `skin_temperature_follows_the_feature_status`() = runTest {
        val status = FeatureStatus(HealthConnectFeatures.FEATURE_STATUS_AVAILABLE)
        val client = RecordingClient(featureStatus = status)
        val sink = HealthConnectRecordSink(client)

        assertTrue(sink.isMetricAvailable(ReverseMetric.SKIN_TEMPERATURE))

        status.answer = HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE
        assertFalse(sink.isMetricAvailable(ReverseMetric.SKIN_TEMPERATURE))

        status.failure = IllegalStateException("feature lookup failed")
        assertFalse(
            "a failing feature check must read as unavailable",
            sink.isMetricAvailable(ReverseMetric.SKIN_TEMPERATURE)
        )

        // Every check asked about the skin temperature feature, nothing else.
        assertEquals(List(3) { HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE }, status.asked)
    }

    @Test
    fun `cancelling_the_feature_check_is_rethrown`() = runTest {
        val status = FeatureStatus(HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE)
        status.failure = CancellationException("sync cancelled")
        val client = RecordingClient(featureStatus = status)

        val thrown = runCatching {
            HealthConnectRecordSink(client).isMetricAvailable(ReverseMetric.SKIN_TEMPERATURE)
        }.exceptionOrNull()

        assertTrue(thrown === status.failure)
    }

    // ------------------------------------------------------------------ //
    //  permissions                                                        //
    // ------------------------------------------------------------------ //

    @Test
    fun `granted_permissions_are_filtered_to_reverse_writes`() = runTest {
        val client = RecordingClient(
            granted = setOf(
                ReverseMetric.HRV.writePermission,
                ReverseMetric.SKIN_TEMPERATURE.writePermission,
                // Reads and writes of other record types are not the reverse export's business.
                "android.permission.health.READ_WEIGHT",
                "android.permission.health.READ_HEART_RATE_VARIABILITY",
                "android.permission.health.WRITE_STEPS"
            )
        )

        assertEquals(
            setOf(ReverseMetric.HRV.writePermission, ReverseMetric.SKIN_TEMPERATURE.writePermission),
            HealthConnectRecordSink(client).grantedWritePermissions()
        )
    }

    @Test
    fun `a_failing_permission_read_grants_nothing`() = runTest {
        val client = RecordingClient(granted = setOf(ReverseMetric.HRV.writePermission))
        client.permissions.failure = IllegalStateException("provider unavailable")

        assertEquals(emptySet<String>(), HealthConnectRecordSink(client).grantedWritePermissions())
    }

    // ------------------------------------------------------------------ //
    //  Harness                                                            //
    // ------------------------------------------------------------------ //

    /** [count] distinct HRV records, one per day from 2025-01-01, under a clock after every one of them. */
    private fun hrvRecords(count: Int): List<Record> =
        (0 until count).map { day ->
            ReverseRecordMapper.hrv(
                GarminHrvNight(LocalDate.of(2025, 1, 1).plusDays(day.toLong()), 50.0),
                ZoneOffset.UTC,
                1L,
                Instant.parse("2100-01-01T00:00:00Z")
            )!!
        }

    /**
     * The fake client with the three members the sink touches under the
     * test's control; everything else is the real [FakeHealthConnectClient].
     */
    private class RecordingClient(
        granted: Set<String> = emptySet(),
        var featureStatus: HealthConnectFeatures = FeatureStatus(HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE),
        private val fake: FakeHealthConnectClient = FakeHealthConnectClient()
    ) : HealthConnectClient by fake {

        val permissions = GrantedPermissions(granted)

        override val permissionController: PermissionController
            get() = permissions

        override val features: HealthConnectFeatures
            get() = featureStatus

        /** Sizes of the successive insert calls, refused ones included. */
        val insertSizes = mutableListOf<Int>()

        /** The records the accepted calls carried, in call order. */
        val insertedRecords = mutableListOf<Record>()

        /** 1-based number of the insert call that throws [failure] instead of inserting. */
        var refusedCall: Int? = null

        var failure: Exception = IllegalStateException("no failure staged")

        private val allTime = TimeRangeFilter.between(Instant.EPOCH, Instant.parse("2200-01-01T00:00:00Z"))

        override suspend fun insertRecords(records: List<Record>): InsertRecordsResponse {
            insertSizes += records.size
            if (insertSizes.size == refusedCall) throw failure
            val response = fake.insertRecords(records)
            insertedRecords += records
            return response
        }

        /** The HRV records the fake holds, read back through its real `readRecords`. */
        suspend fun storedHrvRecords(): List<Record> =
            fake.readRecords(ReadRecordsRequest(HeartRateVariabilityRmssdRecord::class, allTime)).records
    }

    /** Answers every feature query with [answer], or throws [failure] when one is staged. */
    private class FeatureStatus(var answer: Int) : HealthConnectFeatures {
        var failure: Exception? = null

        /** The features asked about, in order. */
        val asked = mutableListOf<Int>()

        override fun getFeatureStatus(feature: Int): Int {
            asked += feature
            failure?.let { throw it }
            return answer
        }
    }

    /** Grants exactly the given permissions; throws [failure] when one is staged. */
    private class GrantedPermissions(private val granted: Set<String>) : PermissionController {
        var failure: Exception? = null

        override suspend fun getGrantedPermissions(): Set<String> {
            failure?.let { throw it }
            return granted
        }

        override suspend fun revokeAllPermissions() = Unit
    }
}
