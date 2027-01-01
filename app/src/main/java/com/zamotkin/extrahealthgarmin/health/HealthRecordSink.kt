package com.zamotkin.extrahealthgarmin.health

import androidx.health.connect.client.records.Record

/**
 * Write seam of the reverse export (Garmin Connect -> Health Connect): what
 * the sync engine asks before writing a metric and what it writes through.
 * Faked in engine tests with plain Kotlin; [HealthConnectRecordSink] is the
 * adapter over the real client.
 *
 * The order is the contract: a metric is written only while its write
 * permission is in [grantedWritePermissions] and [isMetricAvailable] holds
 * (epic requirement R2) - a permission is never probed by writing and
 * catching the SecurityException.
 */
interface HealthRecordSink {

    /** Reverse-export write permissions that are granted right now. */
    suspend fun grantedWritePermissions(): Set<String>

    /** Whether Health Connect can store [metric] on this device right now. */
    suspend fun isMetricAvailable(metric: ReverseMetric): Boolean

    /**
     * Inserts [records] in chunks of at most [ReverseRecordMapper.MAX_INSERT_BATCH], each chunk its own transaction.
     * False when a chunk was refused - the chunks before it stay written, so the caller must not advance its anchor.
     */
    suspend fun insert(records: List<Record>): Boolean
}
