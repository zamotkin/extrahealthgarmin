package com.zamotkin.extrahealthgarmin.health

import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.TemperatureDelta
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminHrvNight
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminSleepNight
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminVo2MaxValue
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminVo2Sport
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Pure mappers from the parsed Garmin wellness values (`garmin/wellness`)
 * to the Health Connect records of the reverse export. A function returns
 * `null` for every value it cannot write - absent, not a finite number,
 * outside the record type's range, zero where zero means "not measured",
 * or a record time still ahead of the clock - because the connect-client
 * constructors throw on such a value: the range is checked here, before
 * any record is built, never by catching.
 *
 * Every record is attributed to the Garmin watch as automatically recorded
 * and carries a `clientRecordId` derived from the metric and the source
 * date alone, so a later export of the same day lands on the same Health
 * Connect record with a higher `clientRecordVersion` instead of a
 * duplicate. Date-only values are stamped at the start of their calendar
 * date in the wearer's zone ([dayStart]) and carry the offset in force at
 * that instant.
 *
 * Health Connect takes no record whose time lies in the future: on API 34+
 * the platform throws from the record constructor (the live check of
 * 2027-01-02), and a unit test never sees it (`Build.VERSION.SDK_INT` is
 * 0 on the JVM). So every mapper takes the pass's `now` and returns null
 * for a record it would have to stamp after it - the instant of a
 * single-value record, the start and the end of an interval alike. Such a
 * value is counted as not written; the engine re-reads yesterday and today
 * on every pass and never journals them, so a later pass writes it with no
 * change to the anchor or journal rules.
 */
object ReverseRecordMapper {

    /** Health Connect's limit on the records of one insert call. */
    const val MAX_INSERT_BATCH = 1000

    /** Inclusive bounds of the written values: the record types' own limits, tightened where zero is no measurement. */
    val HRV_RANGE_MILLIS: ClosedFloatingPointRange<Double> = 1.0..200.0
    val SPO2_RANGE_PERCENT: ClosedFloatingPointRange<Double> = 0.0..100.0
    val RESPIRATION_RANGE_PER_MINUTE: ClosedFloatingPointRange<Double> = 0.0..1000.0
    val VO2_MAX_RANGE: ClosedFloatingPointRange<Double> = 0.0..100.0
    val SKIN_DELTA_RANGE_CELSIUS: ClosedFloatingPointRange<Double> = -30.0..30.0

    /** The device every exported record is attributed to. */
    val GARMIN_WATCH = Device(type = Device.TYPE_WATCH, manufacturer = "Garmin")

    private val ID_DATE: DateTimeFormatter = DateTimeFormatter.BASIC_ISO_DATE

    /**
     * The instant a date-only value is stamped with: the start of [date]
     * in [zone] - the zone's first valid instant of that day, so a date
     * whose midnight a DST gap skips is stamped inside the day.
     */
    fun dayStart(date: LocalDate, zone: ZoneId): Instant =
        date.atStartOfDay(zone).toInstant()

    /** The offset [zone] has in force at [instant] - not a fixed one, so a DST zone writes both of its offsets. */
    fun offsetAt(instant: Instant, zone: ZoneId): ZoneOffset =
        zone.rules.getOffset(instant)

    /** `clientRecordVersion` of a write made on [today] - the epoch day, so a later write wins. */
    fun recordVersion(today: LocalDate): Long = today.toEpochDay()

    /** `"<idPrefix>-yyyyMMdd"`, for example `garmin-hrv-20250115`. */
    fun clientId(metric: ReverseMetric, date: LocalDate): String =
        "${metric.idPrefix}-${date.format(ID_DATE)}"

    /** `garmin-vo2max-running-20250115` or `garmin-vo2max-cycling-20250115`: one record per day and sport. */
    fun vo2ClientId(sport: GarminVo2Sport, date: LocalDate): String =
        "${ReverseMetric.VO2_MAX.idPrefix}-${sport.id}-${date.format(ID_DATE)}"

    /** The night's average RMSSD at the start of its day; null outside [HRV_RANGE_MILLIS] or when that start is after [now]. */
    fun hrv(night: GarminHrvNight, zone: ZoneId, version: Long, now: Instant): HeartRateVariabilityRmssdRecord? {
        val millis = night.lastNightAvgMillis.within(HRV_RANGE_MILLIS) ?: return null
        val time = dayStart(night.calendarDate, zone)
        if (time.isAfter(now)) return null
        return HeartRateVariabilityRmssdRecord(
            time = time,
            zoneOffset = offsetAt(time, zone),
            heartRateVariabilityMillis = millis,
            metadata = watchMetadata(clientId(ReverseMetric.HRV, night.calendarDate), version)
        )
    }

    /** The night's average SpO2 at the start of its day; null outside [SPO2_RANGE_PERCENT] (zero included) or when that start is after [now]. */
    fun spo2(night: GarminSleepNight, zone: ZoneId, version: Long, now: Instant): OxygenSaturationRecord? {
        val percent = night.averageSpo2Percent?.within(SPO2_RANGE_PERCENT) ?: return null
        val time = dayStart(night.calendarDate, zone)
        if (time.isAfter(now)) return null
        return OxygenSaturationRecord(
            time = time,
            zoneOffset = offsetAt(time, zone),
            percentage = Percentage(percent),
            metadata = watchMetadata(clientId(ReverseMetric.SPO2, night.calendarDate), version)
        )
    }

    /** The night's average respiration rate at the start of its day; null outside [RESPIRATION_RANGE_PER_MINUTE] (zero included) or when that start is after [now]. */
    fun respiration(night: GarminSleepNight, zone: ZoneId, version: Long, now: Instant): RespiratoryRateRecord? {
        val rate = night.averageRespirationRate?.within(RESPIRATION_RANGE_PER_MINUTE) ?: return null
        val time = dayStart(night.calendarDate, zone)
        if (time.isAfter(now)) return null
        return RespiratoryRateRecord(
            time = time,
            zoneOffset = offsetAt(time, zone),
            rate = rate,
            metadata = watchMetadata(clientId(ReverseMetric.RESPIRATION, night.calendarDate), version)
        )
    }

    /**
     * One day's estimate for one sport at the start of its day, measured by
     * "other" - Garmin's run estimate is none of the library's named test
     * methods. Null outside [VO2_MAX_RANGE] (zero included) or when that
     * start is after [now].
     */
    fun vo2Max(value: GarminVo2MaxValue, zone: ZoneId, version: Long, now: Instant): Vo2MaxRecord? {
        val vo2 = value.vo2Max.within(VO2_MAX_RANGE) ?: return null
        val time = dayStart(value.calendarDate, zone)
        if (time.isAfter(now)) return null
        return Vo2MaxRecord(
            time = time,
            zoneOffset = offsetAt(time, zone),
            metadata = watchMetadata(vo2ClientId(value.sport, value.calendarDate), version),
            vo2MillilitersPerMinuteKilogram = vo2,
            measurementMethod = Vo2MaxRecord.MEASUREMENT_METHOD_OTHER
        )
    }

    /**
     * The night's skin temperature deviation from the wearer's baseline -
     * all Garmin reports, so no baseline is invented and no absolute
     * temperature is written. The record spans the sleep window when the
     * night has a usable one, else the calendar day, with one delta at the
     * window's midpoint. Null outside [SKIN_DELTA_RANGE_CELSIUS]; a
     * negative or zero deviation is a value and is kept. Null too when the
     * start or the end is after [now] (the calendar day of today ends
     * tomorrow at midnight): Health Connect refuses a future end time like
     * a future instant.
     */
    fun skinTemperature(night: GarminSleepNight, zone: ZoneId, version: Long, now: Instant): SkinTemperatureRecord? {
        val deviation = night.skinTempDeviationC?.within(SKIN_DELTA_RANGE_CELSIUS) ?: return null

        val sleepStart = night.sleepStartEpochMs
        val sleepEnd = night.sleepEndEpochMs
        val start: Instant
        val end: Instant
        if (sleepStart != null && sleepEnd != null && sleepStart < sleepEnd) {
            // The window is used as given, even far from the calendar date
            // (the watch clock may have moved): it is still the night's.
            start = Instant.ofEpochMilli(sleepStart)
            end = Instant.ofEpochMilli(sleepEnd)
        } else {
            start = dayStart(night.calendarDate, zone)
            end = dayStart(night.calendarDate.plusDays(1), zone)
        }
        // Health Connect rejects a window whose start is not before its end
        // (a zone can skip a whole calendar day); never a throw.
        if (!start.isBefore(end)) return null
        if (start.isAfter(now) || end.isAfter(now)) return null

        val midpoint = start.plus(Duration.between(start, end).dividedBy(2))
        return SkinTemperatureRecord(
            startTime = start,
            startZoneOffset = offsetAt(start, zone),
            endTime = end,
            endZoneOffset = offsetAt(end, zone),
            metadata = watchMetadata(clientId(ReverseMetric.SKIN_TEMPERATURE, night.calendarDate), version),
            deltas = listOf(
                SkinTemperatureRecord.Delta(time = midpoint, delta = TemperatureDelta.celsius(deviation))
            ),
            baseline = null,
            measurementLocation = SkinTemperatureRecord.MEASUREMENT_LOCATION_WRIST
        )
    }

    /** Splits [records] into consecutive lists of at most [MAX_INSERT_BATCH]; an empty list stays empty. */
    fun <T : Record> forInsert(records: List<T>): List<List<T>> =
        records.chunked(MAX_INSERT_BATCH)

    /**
     * [value] when the record type can hold it as a measurement: a finite
     * number inside [range], and not zero when the range starts at zero -
     * Garmin reports a zero where it has no SpO2, respiration or VO2
     * estimate, and a zero record would look like a measurement.
     */
    private fun Double.within(range: ClosedFloatingPointRange<Double>): Double? =
        takeIf { isFinite() && it in range && (range.start != 0.0 || it != 0.0) }

    /** Metadata of every exported record: written by the Garmin watch, found again by its id and version. */
    private fun watchMetadata(id: String, version: Long): Metadata =
        Metadata.autoRecorded(GARMIN_WATCH, id, version)
}
