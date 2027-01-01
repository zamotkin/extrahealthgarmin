package com.zamotkin.extrahealthgarmin.health

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pins the reverse export's metric table ([ReverseMetric]) against the three
 * things it has to agree with: the connect-client's own permission strings
 * (a typo would be a permission that can never be granted), the manifest (a
 * missing line is a runtime SecurityException on the first write) and the
 * forward sync's permission sets, which must never request a write. Pure JVM.
 */
class ReverseMetricTest {

    /** The Health Connect record type each metric is written as. */
    private val recordTypeOf = mapOf(
        ReverseMetric.HRV to HeartRateVariabilityRmssdRecord::class,
        ReverseMetric.SPO2 to OxygenSaturationRecord::class,
        ReverseMetric.RESPIRATION to RespiratoryRateRecord::class,
        ReverseMetric.VO2_MAX to Vo2MaxRecord::class,
        ReverseMetric.SKIN_TEMPERATURE to SkinTemperatureRecord::class
    )

    @Test
    fun `write_permissions_equal_the_library_strings`() {
        recordTypeOf.forEach { (metric, recordType) ->
            assertEquals(
                "write permission of $metric",
                HealthPermission.getWritePermission(recordType),
                metric.writePermission
            )
        }
        assertEquals(
            "the set must be exactly the metrics' permissions",
            ReverseMetric.entries.map { it.writePermission }.toSet(),
            ReverseMetric.ALL_WRITE_PERMISSIONS
        )
    }

    @Test
    fun `write_permissions_are_declared_in_the_manifest`() {
        val manifest = File(System.getProperty("user.dir"), "src/main/AndroidManifest.xml").readText()
        ReverseMetric.ALL_WRITE_PERMISSIONS.forEach { permission ->
            assertTrue("the manifest must declare $permission", "android:name=\"$permission\"" in manifest)
        }
    }

    @Test
    fun `write_permissions_are_not_in_the_forward_permission_sets`() {
        val forwardSets = listOf(
            "REQUIRED_PERMISSIONS" to HealthPermissions.REQUIRED_PERMISSIONS,
            "permissionsToRequest(true)" to HealthPermissions.permissionsToRequest(backgroundReadAvailable = true),
            "permissionsToRequest(false)" to HealthPermissions.permissionsToRequest(backgroundReadAvailable = false)
        )
        forwardSets.forEach { (name, forward) ->
            assertTrue(
                "$name must not request a reverse-export write",
                forward.none { it in ReverseMetric.ALL_WRITE_PERMISSIONS }
            )
        }
    }

    @Test
    fun `only_skin_temperature_needs_a_feature`() {
        assertEquals(
            "skin temperature is the one record type behind a Health Connect feature",
            listOf(ReverseMetric.SKIN_TEMPERATURE),
            ReverseMetric.entries.filter { it.needsFeature }
        )
        // Distinct prefixes keep two metrics from ever sharing a client record id.
        assertEquals(
            ReverseMetric.entries.size,
            ReverseMetric.entries.map { it.idPrefix }.toSet().size
        )
    }
}
