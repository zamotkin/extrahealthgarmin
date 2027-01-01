package com.zamotkin.extrahealthgarmin.health

import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.records.Record
import kotlinx.coroutines.CancellationException

/**
 * [HealthRecordSink] over a [HealthConnectClient] - the adapter the sync
 * engine writes through. Never throws: a refused chunk is `false`, a
 * failing feature check reads as unavailable, a failing permission read as
 * no grant (nothing is written on a doubt). Only cancellation propagates.
 * Built by [HealthConnectSource.recordSink]; stateless around its client.
 */
class HealthConnectRecordSink internal constructor(
    private val client: HealthConnectClient
) : HealthRecordSink {

    override suspend fun grantedWritePermissions(): Set<String> =
        try {
            client.permissionController.getGrantedPermissions() intersect ReverseMetric.ALL_WRITE_PERMISSIONS
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Reading the granted permissions failed: ${e.javaClass.simpleName}")
            emptySet()
        }

    override suspend fun isMetricAvailable(metric: ReverseMetric): Boolean {
        if (!metric.needsFeature) return true
        return try {
            // Skin temperature is the one record type behind a Health
            // Connect feature; a provider without it rejects the record.
            client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE) ==
                HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "The feature check failed: ${e.javaClass.simpleName}")
            false
        }
    }

    override suspend fun insert(records: List<Record>): Boolean {
        for (chunk in ReverseRecordMapper.forInsert(records)) {
            try {
                client.insertRecords(chunk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The exception's message is left out on purpose: Health
                // Connect's validation errors quote the record's value.
                Log.w(TAG, "Health Connect refused a chunk of ${chunk.size} records: ${e.javaClass.simpleName}")
                return false
            }
        }
        return true
    }

    private companion object {
        const val TAG = "HealthConnectRecordSink"
    }
}
