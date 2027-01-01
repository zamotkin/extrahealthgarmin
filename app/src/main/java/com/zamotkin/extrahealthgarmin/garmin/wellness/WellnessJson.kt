package com.zamotkin.extrahealthgarmin.garmin.wellness

import com.zamotkin.extrahealthgarmin.garmin.GarminConnectionError
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeParseException

/**
 * Shared JSON seam of the wellness parsers (reverse export): the
 * Cloudflare/HTML guard around parsing, the "no body at all" check and the
 * value-free shape digest behind [WellnessParseResult.UnexpectedShape].
 * Pure JVM — no Android class, no logging, no network.
 */
internal object WellnessJson {

    /** Longest digest; a longer one is cut and ends with [ELLIPSIS]. */
    private const val MAX_DIGEST_LENGTH = 300
    private const val ELLIPSIS = "…"

    /**
     * Parses [body] into a [JSONObject] or a [JSONArray]. A body that is
     * blank or `null` cannot be parsed here — callers test [isEmptyBody]
     * first and report [WellnessParseResult.NoData].
     *
     * An HTML body (first non-blank character `<`) throws [GarminConnectionError]
     * — the Cloudflare case, retryable like the weigh-in parsers; so does
     * malformed JSON.
     */
    fun parseJson(stage: String, body: String): Any {
        val trimmed = body.trimStart()
        if (trimmed.startsWith("<")) {
            throw GarminConnectionError("$stage: HTML response")
        }
        return try {
            if (trimmed.startsWith("[")) JSONArray(body) else JSONObject(body)
        } catch (e: JSONException) {
            // The JSON library's error is NOT kept as the cause: on Android its
            // message ends with the whole response body, and a truncated body
            // can still carry measurement values that a logged stack trace
            // would print (RS-1 review).
            throw GarminConnectionError("$stage: malformed JSON response")
        }
    }

    /** True for a body that carries no JSON at all: blank, or the literal `null`. */
    fun isEmptyBody(body: String): Boolean = body.isBlank() || body.trim() == "null"

    /**
     * A digest of [json]'s shape — key names and JSON types only, never a
     * value. An object reads `object{key:type, key:type}` with sorted keys;
     * an array reads `array[N] of ` followed by the digest of its first
     * element, or `array[0]` when empty. A nested object or array is
     * reported as its type alone. Cut to [MAX_DIGEST_LENGTH] characters,
     * the last one being [ELLIPSIS].
     */
    fun digestOf(json: Any): String {
        val full = describe(json)
        return if (full.length <= MAX_DIGEST_LENGTH) full else full.take(MAX_DIGEST_LENGTH - 1) + ELLIPSIS
    }

    private fun describe(json: Any): String = when (json) {
        is JSONObject -> json.keys().asSequence().sorted()
            .joinToString(prefix = "object{", postfix = "}") { "$it:${typeName(json.opt(it))}" }
        is JSONArray -> if (json.length() == 0) "array[0]" else "array[${json.length()}] of ${describe(json.opt(0))}"
        else -> typeName(json)
    }

    /** The JSON type of a parsed value; a type the library would not produce by parsing reads `unknown`, never its class or text. */
    private fun typeName(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is String -> "string"
        is Number -> "number"
        is Boolean -> "boolean"
        is JSONObject -> "object"
        is JSONArray -> "array"
        else -> "unknown"
    }

    /** The [WellnessParseResult.UnexpectedShape] for [json]: none of a parser's known keys is present. */
    fun unexpectedShape(json: Any): WellnessParseResult.UnexpectedShape =
        WellnessParseResult.UnexpectedShape(digestOf(json))

    /**
     * Garmin's ISO `yyyy-MM-dd` `calendarDate`, or null when the text is
     * absent, null or unparseable — a `2025-02-30` stays unparseable, it is
     * never rolled over into another day.
     */
    fun parseCalendarDate(text: String): LocalDate? =
        try {
            LocalDate.parse(text)
        } catch (e: DateTimeParseException) {
            null
        }
}
