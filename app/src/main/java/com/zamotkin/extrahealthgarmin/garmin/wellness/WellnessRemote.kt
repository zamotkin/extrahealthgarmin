package com.zamotkin.extrahealthgarmin.garmin.wellness

/**
 * Reply to one authenticated Garmin Connect read of the reverse export
 * (Garmin Connect -> Health Connect). The reply is the whole outcome of a
 * request: the sync engine never sees an HTTP code, a token or an exception
 * from the transport — each maps onto one variant, so the engine's handling
 * is one table ([com.zamotkin.extrahealthgarmin.health.ReverseSync]).
 */
sealed class WellnessReply {
    /** Any 2xx. The body may be empty (204) or a no-data form: the parsers tell. */
    class Ok(val body: String) : WellnessReply()

    /** HTTP 404: nothing recorded for that request. Not an error. */
    object NoData : WellnessReply()

    /** The stored session was rejected; nothing else is tried until the next login. */
    object LoginRequired : WellnessReply()

    /** HTTP 429. Never retried inside a pass. */
    object RateLimited : WellnessReply()

    /** Network, server or any other failure. [reason] never carries a value from a response. */
    class Unavailable(val reason: String) : WellnessReply()
}

/** One authenticated Garmin Connect read for the reverse export; paths come from [GarminWellnessPaths]. */
interface WellnessRemote {
    suspend fun get(path: String): WellnessReply
}
