package com.zamotkin.extrahealthgarmin.health

/** Garmin Connect's Android package: the origin of every record its Health Connect sharing writes. */
const val GARMIN_CONNECT_PACKAGE = "com.garmin.android.apps.connectmobile"

/**
 * The loop guard every existing Health Connect reader applies (epic
 * requirement R8). The reverse export writes Garmin's wellness data into
 * Health Connect under this app's package, and Garmin Connect - with its
 * Health Connect sharing enabled - writes what this app uploads back into
 * Health Connect. Either origin read by a forward sync would upload the same
 * measurement to Garmin again on every pass, so a record enters a forward
 * sync only when it comes from neither. Pure: two package names in, a
 * verdict out.
 */
object HcOriginPolicy {

    /** True when a record written by [originPackage] may enter a forward sync: neither Garmin Connect's own echo nor this app's own write. */
    fun isReadable(originPackage: String, ownPackage: String): Boolean =
        originPackage != ownPackage && originPackage != GARMIN_CONNECT_PACKAGE
}
