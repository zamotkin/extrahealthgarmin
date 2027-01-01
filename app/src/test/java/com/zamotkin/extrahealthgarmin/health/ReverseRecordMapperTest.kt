package com.zamotkin.extrahealthgarmin.health

import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminHrvNight
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminSleepNight
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminVo2MaxValue
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminVo2Sport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Pins the pure Garmin -> Health Connect record mappers of the reverse
 * export (task tefal2garmin-reverse-export-l9k.2): stable client ids,
 * midday stamps with the offset in force at the instant, watch attribution,
 * range filtering before any record is constructed, the insert chunking.
 *
 * Plain JVM: `Build.VERSION.SDK_INT` is 0 here, so the connect-client
 * records take their client-side validation path and can be built and read
 * back without a device. All values are synthetic.
 */
class ReverseRecordMapperTest {

    private val utc: ZoneId = ZoneOffset.UTC
    private val berlin: ZoneId = ZoneId.of("Europe/Berlin")
    private val date = LocalDate.of(2025, 1, 15)
    private val version = 20_103L

    // ------------------------------------------------------------------ //
    //  HRV                                                                //
    // ------------------------------------------------------------------ //

    @Test
    fun `hrv_record_carries_value_midday_time_offset_and_stable_id`() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val record = ReverseRecordMapper.hrv(GarminHrvNight(date, 42.5), kolkata, version)

        assertNotNull(record)
        record!!
        assertEquals(42.5, record.heartRateVariabilityMillis, 0.0)
        // 12:00 IST is 06:30 UTC: the offset is the zone's, not a whole hour.
        assertEquals(Instant.parse("2025-01-15T06:30:00Z"), record.time)
        assertEquals(ZoneOffset.ofHoursMinutes(5, 30), record.zoneOffset)
        assertEquals("garmin-hrv-20250115", record.metadata.clientRecordId)
        assertEquals(version, record.metadata.clientRecordVersion)
        assertEquals(Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED, record.metadata.recordingMethod)
        assertEquals(Device.TYPE_WATCH, record.metadata.device?.type)
        assertEquals("Garmin", record.metadata.device?.manufacturer)
    }

    @Test
    fun `same_input_yields_the_same_id`() {
        val night = GarminHrvNight(date, 42.5)
        val first = ReverseRecordMapper.hrv(night, utc, version)!!
        val second = ReverseRecordMapper.hrv(night, utc, version)!!
        // The id depends on the metric and the date only - never on the
        // clock, so a rewrite lands on the same record.
        assertEquals(first.metadata.clientRecordId, second.metadata.clientRecordId)
        assertEquals("garmin-hrv-20250115", ReverseRecordMapper.clientId(ReverseMetric.HRV, date))
        assertEquals("garmin-spo2-20250115", ReverseRecordMapper.clientId(ReverseMetric.SPO2, date))
    }

    @Test
    fun `hrv_outside_the_range_is_skipped_not_thrown`() {
        listOf(0.5, 250.0, 0.0, -10.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
            .forEach { value ->
                assertNull(
                    "HRV $value must be skipped before any record is built",
                    ReverseRecordMapper.hrv(GarminHrvNight(date, value), utc, version)
                )
            }
    }

    @Test
    fun `range_bounds_are_kept`() {
        // The library throws on an out-of-range value, so each bound is
        // checked exactly: the bound itself is a value, one step past it is not.
        assertNotNull(ReverseRecordMapper.hrv(GarminHrvNight(date, 1.0), utc, version))
        assertNotNull(ReverseRecordMapper.hrv(GarminHrvNight(date, 200.0), utc, version))
        assertNull(ReverseRecordMapper.hrv(GarminHrvNight(date, Math.nextDown(1.0)), utc, version))
        assertNull(ReverseRecordMapper.hrv(GarminHrvNight(date, Math.nextUp(200.0)), utc, version))

        assertNotNull(ReverseRecordMapper.spo2(night(averageSpo2Percent = 100.0), utc, version))
        assertNull(ReverseRecordMapper.spo2(night(averageSpo2Percent = Math.nextUp(100.0)), utc, version))

        assertNotNull(ReverseRecordMapper.respiration(night(averageRespirationRate = 1000.0), utc, version))
        assertNull(ReverseRecordMapper.respiration(night(averageRespirationRate = Math.nextUp(1000.0)), utc, version))

        assertNotNull(ReverseRecordMapper.vo2Max(vo2(GarminVo2Sport.RUNNING, 100.0), utc, version))
        assertNull(ReverseRecordMapper.vo2Max(vo2(GarminVo2Sport.RUNNING, Math.nextUp(100.0)), utc, version))

        assertNotNull(ReverseRecordMapper.skinTemperature(night(skinTempDeviationC = 30.0), utc, version))
        assertNotNull(ReverseRecordMapper.skinTemperature(night(skinTempDeviationC = -30.0), utc, version))
        assertNull(ReverseRecordMapper.skinTemperature(night(skinTempDeviationC = Math.nextUp(30.0)), utc, version))
        assertNull(ReverseRecordMapper.skinTemperature(night(skinTempDeviationC = Math.nextDown(-30.0)), utc, version))
    }

    @Test
    fun `zero_is_not_a_measurement`() {
        // Garmin reports 0 for a missing SpO2 / respiration / VO2 estimate:
        // a zero would be a plausible-looking record with no measurement in it.
        assertNull(ReverseRecordMapper.spo2(night(averageSpo2Percent = 0.0), utc, version))
        assertNull(ReverseRecordMapper.spo2(night(averageSpo2Percent = -0.0), utc, version))
        assertNull(ReverseRecordMapper.respiration(night(averageRespirationRate = 0.0), utc, version))
        assertNull(ReverseRecordMapper.vo2Max(vo2(GarminVo2Sport.CYCLING, 0.0), utc, version))
        // Negative values are outside the record's range too.
        assertNull(ReverseRecordMapper.spo2(night(averageSpo2Percent = -1.0), utc, version))
        assertNull(ReverseRecordMapper.respiration(night(averageRespirationRate = -1.0), utc, version))
        assertNull(ReverseRecordMapper.vo2Max(vo2(GarminVo2Sport.CYCLING, -1.0), utc, version))
    }

    @Test
    fun `absent_values_are_skipped`() {
        val bare = night()
        assertNull(ReverseRecordMapper.spo2(bare, utc, version))
        assertNull(ReverseRecordMapper.respiration(bare, utc, version))
        assertNull(ReverseRecordMapper.skinTemperature(bare, utc, version))
    }

    // ------------------------------------------------------------------ //
    //  SpO2 and respiration                                               //
    // ------------------------------------------------------------------ //

    @Test
    fun `spo2_and_respiration_come_from_the_sleep_night`() {
        val night = night(averageSpo2Percent = 96.5, averageRespirationRate = 15.0)

        val spo2 = ReverseRecordMapper.spo2(night, utc, version)
        assertNotNull(spo2)
        assertEquals(96.5, spo2!!.percentage.value, 0.0)
        assertEquals(Instant.parse("2025-01-15T12:00:00Z"), spo2.time)
        assertEquals(ZoneOffset.UTC, spo2.zoneOffset)
        assertEquals("garmin-spo2-20250115", spo2.metadata.clientRecordId)
        assertEquals(version, spo2.metadata.clientRecordVersion)
        assertEquals(Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED, spo2.metadata.recordingMethod)
        assertEquals(Device.TYPE_WATCH, spo2.metadata.device?.type)

        val respiration = ReverseRecordMapper.respiration(night, utc, version)
        assertNotNull(respiration)
        assertEquals(15.0, respiration!!.rate, 0.0)
        assertEquals(Instant.parse("2025-01-15T12:00:00Z"), respiration.time)
        assertEquals("garmin-respiration-20250115", respiration.metadata.clientRecordId)
        assertEquals(version, respiration.metadata.clientRecordVersion)
        assertEquals(Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED, respiration.metadata.recordingMethod)
        assertEquals(Device.TYPE_WATCH, respiration.metadata.device?.type)
    }

    @Test
    fun `offset_follows_the_instant_in_a_dst_zone`() {
        // The same noon in Berlin is +01:00 in January and +02:00 in July.
        val winter = ReverseRecordMapper.hrv(GarminHrvNight(LocalDate.of(2025, 1, 15), 42.5), berlin, version)!!
        assertEquals(Instant.parse("2025-01-15T11:00:00Z"), winter.time)
        assertEquals(ZoneOffset.ofHours(1), winter.zoneOffset)

        val summer = ReverseRecordMapper.hrv(GarminHrvNight(LocalDate.of(2025, 7, 15), 42.5), berlin, version)!!
        assertEquals(Instant.parse("2025-07-15T10:00:00Z"), summer.time)
        assertEquals(ZoneOffset.ofHours(2), summer.zoneOffset)

        assertEquals(Instant.parse("2025-07-15T10:00:00Z"), ReverseRecordMapper.midday(LocalDate.of(2025, 7, 15), berlin))
        assertEquals(ZoneOffset.ofHours(2), ReverseRecordMapper.offsetAt(summer.time, berlin))
    }

    // ------------------------------------------------------------------ //
    //  VO2 max                                                            //
    // ------------------------------------------------------------------ //

    @Test
    fun `vo2_running_and_cycling_have_different_ids_and_method_other`() {
        val running = ReverseRecordMapper.vo2Max(vo2(GarminVo2Sport.RUNNING, 48.5), utc, version)
        val cycling = ReverseRecordMapper.vo2Max(vo2(GarminVo2Sport.CYCLING, 41.0), utc, version)

        assertNotNull(running)
        assertNotNull(cycling)
        assertEquals("garmin-vo2max-running-20250115", running!!.metadata.clientRecordId)
        assertEquals("garmin-vo2max-cycling-20250115", cycling!!.metadata.clientRecordId)
        assertEquals(48.5, running.vo2MillilitersPerMinuteKilogram, 0.0)
        assertEquals(41.0, cycling.vo2MillilitersPerMinuteKilogram, 0.0)
        assertEquals(Instant.parse("2025-01-15T12:00:00Z"), running.time)
        assertEquals(version, running.metadata.clientRecordVersion)
        // Garmin's estimate is not one of the library's named test methods.
        assertEquals(Vo2MaxRecord.MEASUREMENT_METHOD_OTHER, running.measurementMethod)
        assertEquals(Vo2MaxRecord.MEASUREMENT_METHOD_OTHER, cycling.measurementMethod)
        assertEquals(Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED, running.metadata.recordingMethod)
        assertEquals(Device.TYPE_WATCH, running.metadata.device?.type)
        assertEquals("Garmin", running.metadata.device?.manufacturer)
    }

    // ------------------------------------------------------------------ //
    //  Skin temperature                                                   //
    // ------------------------------------------------------------------ //

    @Test
    fun `skin_temperature_uses_the_sleep_window_with_the_delta_at_the_midpoint`() {
        // Berlin put its clocks forward at 02:00 on 2025-03-30: a window
        // straddling the change has two offsets, both of which are recorded.
        val start = Instant.parse("2025-03-30T00:30:00Z")
        val end = Instant.parse("2025-03-30T09:30:00Z")
        val night = GarminSleepNight(
            calendarDate = LocalDate.of(2025, 3, 30),
            sleepStartEpochMs = start.toEpochMilli(),
            sleepEndEpochMs = end.toEpochMilli(),
            averageSpo2Percent = null,
            averageRespirationRate = null,
            skinTempDeviationC = 1.4
        )

        val record = ReverseRecordMapper.skinTemperature(night, berlin, version)

        assertNotNull(record)
        record!!
        assertEquals(start, record.startTime)
        assertEquals(end, record.endTime)
        assertEquals(ZoneOffset.ofHours(1), record.startZoneOffset)
        assertEquals(ZoneOffset.ofHours(2), record.endZoneOffset)
        assertEquals(1, record.deltas.size)
        assertEquals(Instant.parse("2025-03-30T05:00:00Z"), record.deltas.single().time)
        assertEquals(1.4, record.deltas.single().delta.inCelsius, 0.0)
        assertEquals(SkinTemperatureRecord.MEASUREMENT_LOCATION_WRIST, record.measurementLocation)
        // A deviation from the wearer's baseline is all Garmin reports: no
        // absolute baseline is invented.
        assertNull(record.baseline)
        assertEquals("garmin-skintemp-20250330", record.metadata.clientRecordId)
        assertEquals(version, record.metadata.clientRecordVersion)
        assertEquals(Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED, record.metadata.recordingMethod)
        assertEquals(Device.TYPE_WATCH, record.metadata.device?.type)
    }

    @Test
    fun `skin_window_far_from_its_calendar_date_is_used_as_given`() {
        // The watch clock moved: the window is nowhere near the date Garmin
        // filed the night under. It is still the night's window.
        val start = Instant.parse("2025-04-02T22:00:00Z")
        val end = Instant.parse("2025-04-03T06:00:00Z")
        val night = night(skinTempDeviationC = 0.6).copy(
            calendarDate = LocalDate.of(2025, 3, 29),
            sleepStartEpochMs = start.toEpochMilli(),
            sleepEndEpochMs = end.toEpochMilli()
        )

        val record = ReverseRecordMapper.skinTemperature(night, berlin, version)!!

        assertEquals(start, record.startTime)
        assertEquals(end, record.endTime)
        assertEquals(ZoneOffset.ofHours(2), record.startZoneOffset)
        assertEquals(Instant.parse("2025-04-03T02:00:00Z"), record.deltas.single().time)
        assertEquals("garmin-skintemp-20250329", record.metadata.clientRecordId)
    }

    @Test
    fun `skin_temperature_without_a_window_spans_the_calendar_day`() {
        // No sleep window: the record covers the calendar day. 2025-03-30 in
        // Berlin is 23 hours long, so the day's two ends have different offsets.
        val night = night(skinTempDeviationC = -0.8).copy(calendarDate = LocalDate.of(2025, 3, 30))

        val record = ReverseRecordMapper.skinTemperature(night, berlin, version)

        assertNotNull(record)
        record!!
        assertEquals(Instant.parse("2025-03-29T23:00:00Z"), record.startTime)
        assertEquals(Instant.parse("2025-03-30T22:00:00Z"), record.endTime)
        assertEquals(ZoneOffset.ofHours(1), record.startZoneOffset)
        assertEquals(ZoneOffset.ofHours(2), record.endZoneOffset)
        assertEquals(Instant.parse("2025-03-30T10:30:00Z"), record.deltas.single().time)
        assertEquals(-0.8, record.deltas.single().delta.inCelsius, 0.0)
        assertEquals(SkinTemperatureRecord.MEASUREMENT_LOCATION_WRIST, record.measurementLocation)
        assertNull(record.baseline)
    }

    @Test
    fun `skin_temperature_with_an_unusable_window_spans_the_calendar_day`() {
        // An inverted window (the end before the start) is no window: the
        // calendar day is used, never a record the library would reject.
        val night = night(skinTempDeviationC = 0.6).copy(
            sleepStartEpochMs = 1_700_000_000_000L,
            sleepEndEpochMs = 1_600_000_000_000L
        )

        val record = ReverseRecordMapper.skinTemperature(night, utc, version)

        assertNotNull(record)
        assertEquals(Instant.parse("2025-01-15T00:00:00Z"), record!!.startTime)
        assertEquals(Instant.parse("2025-01-16T00:00:00Z"), record.endTime)
    }

    @Test
    fun `skin_temperature_delta_outside_30_is_skipped`() {
        listOf(30.5, -30.5, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
            .forEach { value ->
                assertNull(
                    "skin temperature deviation $value must be skipped before any record is built",
                    ReverseRecordMapper.skinTemperature(night(skinTempDeviationC = value), utc, version)
                )
            }
    }

    @Test
    fun `negative_and_zero_deviations_are_kept`() {
        val below = ReverseRecordMapper.skinTemperature(night(skinTempDeviationC = -1.2), utc, version)
        assertNotNull(below)
        assertEquals(-1.2, below!!.deltas.single().delta.inCelsius, 0.0)

        val atBaseline = ReverseRecordMapper.skinTemperature(night(skinTempDeviationC = 0.0), utc, version)
        assertNotNull(atBaseline)
        assertEquals(0.0, atBaseline!!.deltas.single().delta.inCelsius, 0.0)
    }

    // ------------------------------------------------------------------ //
    //  Version and chunking                                               //
    // ------------------------------------------------------------------ //

    @Test
    fun `record_version_is_the_epoch_day`() {
        assertEquals(20_103L, ReverseRecordMapper.recordVersion(LocalDate.of(2025, 1, 15)))
        assertEquals(0L, ReverseRecordMapper.recordVersion(LocalDate.of(1970, 1, 1)))
        // A rewrite on a later day carries a higher version, so it wins.
        val today = ReverseRecordMapper.recordVersion(LocalDate.of(2025, 1, 15))
        val later = ReverseRecordMapper.recordVersion(LocalDate.of(2025, 1, 16))
        assertTrue(later > today)
    }

    @Test
    fun `for_insert_splits_at_1000`() {
        assertTrue(ReverseRecordMapper.forInsert(hrvRecords(0)).isEmpty())
        assertEquals(listOf(1), ReverseRecordMapper.forInsert(hrvRecords(1)).map { it.size })
        assertEquals(listOf(1_000), ReverseRecordMapper.forInsert(hrvRecords(1_000)).map { it.size })
        assertEquals(listOf(1_000, 1), ReverseRecordMapper.forInsert(hrvRecords(1_001)).map { it.size })
        assertEquals(listOf(1_000, 1_000, 500), ReverseRecordMapper.forInsert(hrvRecords(2_500)).map { it.size })

        // Chunks are consecutive and keep the order: nothing is lost or repeated.
        val records = hrvRecords(2_500)
        assertEquals(records, ReverseRecordMapper.forInsert(records).flatten())
    }

    // ------------------------------------------------------------------ //
    //  Fixtures                                                           //
    // ------------------------------------------------------------------ //

    private fun night(
        averageSpo2Percent: Double? = null,
        averageRespirationRate: Double? = null,
        skinTempDeviationC: Double? = null
    ) = GarminSleepNight(
        calendarDate = date,
        sleepStartEpochMs = null,
        sleepEndEpochMs = null,
        averageSpo2Percent = averageSpo2Percent,
        averageRespirationRate = averageRespirationRate,
        skinTempDeviationC = skinTempDeviationC
    )

    private fun vo2(sport: GarminVo2Sport, value: Double) = GarminVo2MaxValue(date, sport, value)

    /** [count] distinct HRV records, one per day from 2025-01-01. */
    private fun hrvRecords(count: Int): List<Record> =
        (0 until count).map { day ->
            ReverseRecordMapper.hrv(
                GarminHrvNight(LocalDate.of(2025, 1, 1).plusDays(day.toLong()), 50.0),
                utc,
                version
            )!!
        }
}
