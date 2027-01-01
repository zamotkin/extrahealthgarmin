package com.zamotkin.extrahealthgarmin.health

/**
 * The five metrics of the reverse export (Garmin Connect -> Health
 * Connect), each with the Health Connect permission its record type needs,
 * the prefix of every client record id written for it and whether its
 * record type depends on a Health Connect feature the device may lack.
 *
 * The single source of the export's write permissions: the manifest declares
 * exactly [ALL_WRITE_PERMISSIONS] (ReverseMetricTest pins both against the
 * connect-client's own strings), and the forward sync never requests any of
 * them - each is optional and asked for only when the user turns its metric
 * on.
 */
enum class ReverseMetric(
    /** Health Connect write permission of this metric's record type. */
    val writePermission: String,
    /** Prefix of every client record id this metric writes. */
    val idPrefix: String,
    /** True when the record type needs a feature the device may lack. */
    val needsFeature: Boolean = false
) {
    HRV("android.permission.health.WRITE_HEART_RATE_VARIABILITY", "garmin-hrv"),
    SPO2("android.permission.health.WRITE_OXYGEN_SATURATION", "garmin-spo2"),
    RESPIRATION("android.permission.health.WRITE_RESPIRATORY_RATE", "garmin-respiration"),
    VO2_MAX("android.permission.health.WRITE_VO2_MAX", "garmin-vo2max"),
    SKIN_TEMPERATURE("android.permission.health.WRITE_SKIN_TEMPERATURE", "garmin-skintemp", needsFeature = true);

    companion object {
        /** Every write permission of the metrics: the subset of Health Connect's grants the export writes under. */
        val ALL_WRITE_PERMISSIONS: Set<String> = entries.mapTo(mutableSetOf()) { it.writePermission }
    }
}
