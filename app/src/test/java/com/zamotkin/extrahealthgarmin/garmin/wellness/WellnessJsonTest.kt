package com.zamotkin.extrahealthgarmin.garmin.wellness

import com.zamotkin.extrahealthgarmin.garmin.GarminConnectionError
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The shared JSON seam of the reverse-export parsers: the Cloudflare guard
 * (a WAF page is a retryable connection error, never a "schema changed"
 * report), the malformed-JSON guard and the value-free shape digest.
 */
class WellnessJsonTest {

    @Test
    fun `blank_and_null_body_are_empty`() {
        listOf("", "   ", "\n\t ", "null", "  null\n").forEach { body ->
            assertTrue("'$body' must read as empty", WellnessJson.isEmptyBody(body))
        }
        listOf("{}", "[]", "nulll", "{null", "\"null\"", "0").forEach { body ->
            assertFalse("'$body' is a body with content", WellnessJson.isEmptyBody(body))
        }
    }

    @Test
    fun `html_body_is_connection_error_not_unknown_shape`() {
        val challenge = "<!DOCTYPE html><html><head><title>Just a moment...</title></head>" +
            "<body>cf-challenge-window cloudflare</body></html>"
        listOf(challenge, "  \n$challenge", "<html>blocked</html>", "<!-- waf -->").forEach { body ->
            try {
                WellnessJson.parseJson("HRV range", body)
                fail("expected GarminConnectionError for an HTML body")
            } catch (e: GarminConnectionError) {
                assertTrue("message must name the stage and the HTML: ${e.message}",
                    e.message!!.contains("HRV range") && e.message!!.contains("HTML response"))
            }
        }
    }

    @Test
    fun `truncated_json_is_connection_error`() {
        listOf(
            """{"hrvSummaries":[{"calendarDate":"2026-01-08","lastNightAvg":4""",
            """{"dailySleepDTO":{"id":1770766200000,"calendarDate":"2026-01-08""",
            """[{"generic":{"calendarDate":"2026-01-08"},"cycling":null""",
            """{"metrics":[{"generic":""",
            "{",
            "["
        ).forEach { body ->
            try {
                WellnessJson.parseJson("Sleep night", body)
                fail("expected GarminConnectionError for a truncated body: $body")
            } catch (e: GarminConnectionError) {
                assertTrue("message must name the stage and the malformed JSON: ${e.message}",
                    e.message!!.contains("Sleep night") && e.message!!.contains("malformed JSON response"))
                // The library's own error quotes the whole body on Android; as a
                // cause it would reach any logged stack trace.
                assertNull("no cause: the JSON error's message carries the response body", e.cause)
            }
        }
    }

    /** Catches a digest that leaks a response value while describing the shape. */
    @Test
    fun `digest_lists_sorted_keys_and_types_but_no_values`() {
        val body = """{"zebra":"$SENTINEL","mid":987654.5,"flag":true,"nil":null,""" +
            """"nested":{"deep":"$SENTINEL"},"arr":["$SENTINEL",1]}"""

        val digest = WellnessJson.digestOf(WellnessJson.parseJson("HRV range", body))

        assertEquals(
            "object{arr:array, flag:boolean, mid:number, nested:object, nil:null, zebra:string}",
            digest
        )
        assertFalse("a string value must never appear: $digest", digest.contains(SENTINEL))
        assertFalse("a number value must never appear: $digest", digest.contains("987654"))
        assertFalse("a nested object's keys stay out: $digest", digest.contains("deep"))
    }

    @Test
    fun `digest_of_array_names_first_element_keys`() {
        assertEquals(
            "array[3] of object{a:object, z:number}",
            WellnessJson.digestOf(WellnessJson.parseJson("VO2 max", """[{"z":1,"a":{"deep":2}},"x",null]"""))
        )
        assertEquals("array[0]", WellnessJson.digestOf(WellnessJson.parseJson("VO2 max", "[]")))
        assertEquals(
            "array[2] of array[1] of string",
            WellnessJson.digestOf(WellnessJson.parseJson("VO2 max", """[["x"],[]]"""))
        )
    }

    @Test
    fun `digest_is_capped_at_300_characters`() {
        val wide = JSONObject()
        repeat(40) { wide.put("key${it.toString().padStart(2, '0')}", it) }

        val digest = WellnessJson.digestOf(wide)

        assertEquals("a long key set is cut to 300 characters", 300, digest.length)
        assertTrue("the cut is marked by one trailing ellipsis: $digest", digest.endsWith("…"))
        assertFalse("exactly one ellipsis: $digest", digest.dropLast(1).contains("…"))
        assertTrue("the start of the digest survives the cut: $digest", digest.startsWith("object{key00:number, key01:number"))
    }

    @Test
    fun `parse_json_returns_an_object_or_an_array_by_its_first_bracket`() {
        assertTrue(WellnessJson.parseJson("HRV range", """{"hrvSummaries":[]}""") is JSONObject)
        assertTrue(WellnessJson.parseJson("VO2 max", "\n [{\"generic\":null}]") is JSONArray)
    }

    /** Empty and `null` bodies are the callers' job ([WellnessJson.isEmptyBody]); bare literals are no JSON document. */
    @Test
    fun `bare_literals_cannot_be_parsed_by_this_function`() {
        listOf("", "   ", "null", "true", "42", "\"text\"").forEach { body ->
            try {
                WellnessJson.parseJson("Sleep night", body)
                fail("expected GarminConnectionError for '$body'")
            } catch (e: GarminConnectionError) {
                assertTrue("message must say malformed: ${e.message}", e.message!!.contains("malformed JSON response"))
            }
        }
    }

    @Test
    fun `digest_of_scalars_is_their_type_name`() {
        assertEquals("string", WellnessJson.digestOf("x"))
        assertEquals("number", WellnessJson.digestOf(1))
        assertEquals("number", WellnessJson.digestOf(2.5))
        assertEquals("boolean", WellnessJson.digestOf(true))
        assertEquals("null", WellnessJson.digestOf(JSONObject.NULL))
        assertEquals("object{}", WellnessJson.digestOf(JSONObject()))
    }

    private companion object {
        /** A value that must never reach a digest. */
        const val SENTINEL = "SENTINEL_zq7vNeverPrintMe"
    }
}
