package com.zamotkin.extrahealthgarmin.health

import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.testing.populatedWithTestValues
import androidx.health.connect.client.units.Pressure
import androidx.health.connect.client.units.Volume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

/**
 * Pins the loop guard of the reverse export (epic requirement R8): once
 * this app writes Garmin's wellness data into Health Connect, every
 * existing Health Connect reader must drop the app's own records, exactly
 * as it already drops Garmin Connect's echo - otherwise the next forward
 * sync would read the record and upload it back to Garmin.
 *
 * The mapper tests use real connect-client records with the three origins
 * that matter; [populatedWithTestValues] is the testing library's own way
 * of giving a record a chosen `DataOrigin` (the `Metadata` constructor is
 * internal by design and is never called here).
 */
class HcOriginPolicyTest {

    private val ownPackage = "com.zamotkin.extrahealthgarmin"
    private val otherPackage = "com.example.scale"
    private val at = Instant.parse("2025-01-15T08:00:00Z")

    @Test
    fun `garmin_and_own_origins_are_not_readable`() {
        assertFalse(HcOriginPolicy.isReadable(GARMIN_CONNECT_PACKAGE, ownPackage))
        assertFalse(HcOriginPolicy.isReadable(ownPackage, ownPackage))
    }

    @Test
    fun `any_other_origin_is_readable`() {
        assertTrue(HcOriginPolicy.isReadable(otherPackage, ownPackage))
        // Every origin but the two excluded ones, whoever the reader is.
        assertTrue(HcOriginPolicy.isReadable("com.example.watch", ownPackage))
        assertTrue(HcOriginPolicy.isReadable(otherPackage, "com.example.other.app"))
    }

    @Test
    fun `blood_pressure_mapper_drops_own_and_garmin_origins`() {
        val other = bloodPressure(otherPackage).toHcBloodPressure(ownPackage)
        assertNotNull(other)
        assertEquals(120, other!!.systolic)
        assertEquals(80, other.diastolic)
        assertEquals(at.toEpochMilli(), other.epochMs)
        assertEquals(0, other.zoneOffsetSeconds)

        assertNull(bloodPressure(ownPackage).toHcBloodPressure(ownPackage))
        assertNull(bloodPressure(GARMIN_CONNECT_PACKAGE).toHcBloodPressure(ownPackage))
    }

    @Test
    fun `hydration_mapper_drops_own_and_garmin_origins`() {
        val other = hydration(otherPackage).toHcHydration(ownPackage)
        assertNotNull(other)
        assertEquals(250.0, other!!.volumeMl, 0.0)
        assertEquals(at.toEpochMilli(), other.epochMs)

        assertNull(hydration(ownPackage).toHcHydration(ownPackage))
        assertNull(hydration(GARMIN_CONNECT_PACKAGE).toHcHydration(ownPackage))
    }

    /** A blood pressure reading written by [originPackage]. */
    private fun bloodPressure(originPackage: String): BloodPressureRecord = BloodPressureRecord(
        time = at,
        zoneOffset = ZoneOffset.UTC,
        metadata = metadataWrittenBy(originPackage),
        systolic = Pressure.millimetersOfMercury(120.0),
        diastolic = Pressure.millimetersOfMercury(80.0)
    )

    /** A hydration entry written by [originPackage]. */
    private fun hydration(originPackage: String): HydrationRecord = HydrationRecord(
        startTime = at,
        startZoneOffset = ZoneOffset.UTC,
        endTime = at.plusSeconds(60),
        endZoneOffset = ZoneOffset.UTC,
        volume = Volume.milliliters(250.0),
        metadata = metadataWrittenBy(originPackage)
    )

    private fun metadataWrittenBy(originPackage: String): Metadata =
        Metadata.autoRecorded(ReverseRecordMapper.GARMIN_WATCH)
            .populatedWithTestValues(dataOrigin = DataOrigin(originPackage))
}
