package com.zamotkin.extrahealthgarmin.garmin.wellness

/**
 * Outcome of parsing one Garmin Connect wellness response for the reverse
 * export (Garmin Connect -> Health Connect). Every parser of this package
 * returns it so the sync engine can tell "nothing to export" apart from
 * "Garmin changed the response" — the first is a normal, silent case; the
 * second is reported, with a digest of key names and JSON types only.
 *
 * Transport-level problems (an empty line, a Cloudflare page, malformed
 * JSON) are not a parse result: they surface as [com.zamotkin.extrahealthgarmin.garmin.GarminConnectionError]
 * and stay retryable, like the weigh-in parsers.
 */
sealed class WellnessParseResult<out T> {
    /** The response parsed. [items] is empty when the payload is well-formed but holds no usable value. */
    data class Parsed<T>(val items: List<T>) : WellnessParseResult<T>()
    /** Nothing to export for this request. Not an error. */
    object NoData : WellnessParseResult<Nothing>()
    /** Valid JSON, but none of the keys this parser knows is present. [digest] names keys and JSON types only — never a value. */
    data class UnexpectedShape(val digest: String) : WellnessParseResult<Nothing>()
}
