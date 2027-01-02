package com.zamotkin.extrahealthgarmin

import com.zamotkin.extrahealthgarmin.data.UploadOutcome
import com.zamotkin.extrahealthgarmin.omron.BloodPressureReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Guard test of epic tefal2garmin-gar (release 3.4.0), requirement R1: no
 * log statement in ANY build variant may print a Bluetooth device address
 * or a measurement value (blood pressure, weigh-in composition) — readings
 * are logged as counts. Release builds strip nothing (minify keeps Log
 * calls), so the rules below hold for debug and release alike.
 *
 * Plain JUnit on purpose (the module's unit tests run with
 * `returnDefaultValues = true`, no Robolectric): the sources are scanned
 * as text by [KotlinSourceScanner], whose lexer is pinned by its own tests
 * further down this file. The rules:
 *
 *  - Rule 1 — inside every `Log.[vdiwe](..)` call, no interpolated
 *    expression may name an address/mac, a measurement field of the
 *    weigh-in, blood-pressure or reverse-export models (a member access
 *    whose name carries a stem at a word start: `.systolic`/`.diastolic`/
 *    `.pulse`/`.heartRate`/`.height`/`.weight`/`.percentFat`/`.bmi`/
 *    `.lastNightAvg`/`.averageSpo2Percent`/`.averageRespirationRate`/...),
 *    a bare reading collection, or a bare sensitive
 *    object (`$source`, `$device`, `$night`, `$this`, ...) whose default
 *    `toString()` carries values or an address; and no non-literal operand
 *    of a `+`-concatenated message may name an address or a measurement
 *    field. The coverage of the reverse export's declared fields is proven
 *    against the production sources by
 *    [every_reverse_export_property_is_covered_by_the_log_guard].
 *  - Rule 2 — NO string template anywhere in the scanned sources may
 *    interpolate an address outside [addressAllowlist]. This is what keeps
 *    addresses out of exception messages and any future reason/detail text
 *    that may end up logged.
 *  - Rule 3 — no `XxxException(`/`XxxError(` message template may
 *    interpolate an address, a measurement field, a bare reading
 *    collection, a bare sensitive object or a bare `$this` - the same
 *    expression checks Rule 1 applies to Log calls, because a thrown
 *    message reaches the logs verbatim.
 *  - Rule 4 — inside a `catch` whose caught type is `JSONException`, no
 *    `Log.` call may pass the caught exception as its throwable argument,
 *    nor print it or its message any other way: on Android the message of
 *    a `JSONException` ends with the text being parsed, so a corrupted
 *    state file would print its readings into the log. The exception's
 *    class name is the only thing about it that may be logged
 *    ([a_json_exception_is_never_passed_to_a_log_call]).
 *
 * The scanned source roots (all three mandatory, see [sourceRootSpecs]):
 * `src/main/java`, `src/debug/java` and `src/release/java`, with a
 * "enough Log calls found" floor per root so the scanner can never silently
 * scan nothing.
 *
 * ### What this guard does not catch
 *
 *  - whole-object interpolation through one member hop (`${it.source}` -
 *    a member access passes the bare-name rule);
 *  - whole sensitive objects or collections in `+`-concatenated operands
 *    (`"n " + readings` - the concat rule checks addresses and
 *    measurement fields only);
 *  - values passed through a locally renamed variable without a member
 *    path (`val v = r.systolic; "$v"`);
 *  - values inside a message string built outside the Log call and passed
 *    as a variable (`val m = "w $weight"; Log.w(TAG, m)`);
 *  - messages assembled with `buildString`/`append`;
 *  - text inside exception messages thrown by platform or third-party code
 *    and logged through the throwable argument of `Log.x`;
 *  - data classes outside the sensitive-name lists interpolated whole
 *    (`$user`, `$profile`);
 *  - free-text reason strings logged through a property (`outcome.reason`)
 *    when the text was assembled elsewhere from an exception message - keep
 *    such reasons static.
 *
 * Plus the structural backstop for the routine leak path:
 * [UploadOutcome.BpUploaded.toString] prints counts, never the readings.
 *
 * Deliberately out of scope (epic decision): the debug-only
 * [com.zamotkin.extrahealthgarmin.garmin.RedactingHttpLogger] HTTP wire
 * dump, and the `toString()` of reading/device types other than BpUploaded
 * (useful in test failure messages).
 */
class NoSensitiveDataInLogsTest {

    // ------------------------------------------------------------------ //
    //  The rules (exact regular expressions)                              //
    // ------------------------------------------------------------------ //

    /** `address` / `mac` as whole words, case-insensitive (`\b` keeps `dialog` and `machine` out). */
    private val addressWord = Regex("(?i)\\baddress\\b|\\bmac\\b")

    /**
     * Measurement fields of the weigh-in, blood-pressure and reverse-export
     * models as property accesses. A stem counts wherever it starts a word
     * of the member's name - right after the dot (`.systolic`,
     * `.systolicMmHg`, `.heightMeters`, `.weightKg`, `.boneMassKg`), after
     * an underscore (`HEART_RATE`) or at a camel-case hump
     * (`.averageSpo2Percent`, `.averageRespirationRate`,
     * `.restingHeartRate`) - the RS-4 review found the dot-anchored form
     * blind to the production names - while the same letters inside an
     * ordinary word do not (`generated`, `integrated`, `moderate` carry no
     * `rate`). Matching ignores case. `pulse(?!less)` keeps the UI counter
     * `.pulselessCount` out, `hydration(?!Granted)` keeps the permission
     * flag `.hydrationGranted` out.
     *
     * The reverse export's fields (epic tefal2garmin-reverse-export, R11):
     * the Garmin night's HRV, RMSSD, SpO2, respiration, sleep window and
     * skin temperature (`lastNightAvg`, `sleepStart`, `sleepEnd`,
     * `skinTemp`), the VO2 estimates and everything a parsed night or rate
     * carries (`temperature`, `percentage`, `rate`, `delta`, `baseline`).
     * [every_reverse_export_property_is_covered_by_the_log_guard] reads the
     * production declarations and proves the coverage.
     */
    private val measurementField = Regex(
        "\\.\\w*?(?:(?<=\\.)|(?<=_)|(?<=[a-z0-9])(?=[A-Z]))" +
            "(?i:systolic|diastolic|pulse(?!less)|heartRate|height|weight|percentFat|bmi|boneMass|leanBodyMass|bodyWater|water|" +
            "basalMetabolicRate|hydration(?!Granted)|volumeMl|valueMl|" +
            "hrv|rmssd|spo2|oxygenSaturation|respir|vo2|skinTemp|lastNightAvg|sleepStart|sleepEnd|" +
            "temperature|percentage|rate|delta|baseline)" +
            "\\w*\\b"
    )

    /**
     * A bare collection of readings (`confirmedRecords`, `.readings`, `.records`,
     * `.measurements`) NOT immediately followed by `.size` or `.count()` — i.e. the
     * collection itself would be printed, not its count.
     */
    private val bareReadingCollection =
        Regex("(?i)(?:\\b|\\.)(confirmedRecords|readings|records|measurements)\\b(?!\\.(size|count\\(\\)))")

    /**
     * A bare identifier interpolation (no member access, no call) whose
     * name is one of the sensitive objects - their default `toString()`
     * carries values or a Bluetooth address. `${source.name}` and
     * `${records.size}` are member accesses and stay allowed. A bare
     * `night`/`nights` (a parsed Garmin night, whose data class prints
     * every value) trips since the reverse export (R11).
     */
    private val bareSensitiveName =
        Regex("^(readings?|records?|measurements?|sources?|devices?|weighIns?|entit(y|ies)|nights?)$")

    /**
     * Files whose string templates may interpolate an address without it ever
     * reaching a log. Every entry needs a one-line justification, and
     * [allowlistEntriesAreStillNeeded] fails when an entry goes stale — there
     * are no "temporary" entries.
     */
    private val addressAllowlist = mapOf(
        "com/zamotkin/extrahealthgarmin/devices/ble1810/Ble1810FingerprintJournal.kt" to
            "the template builds the per-device journal FILE NAME from the persisted address (serialization); never logged",
        "com/zamotkin/extrahealthgarmin/omron/protocol/SessionFrameCodec.kt" to
            "'address' there is a 16-bit EEPROM register offset (an Int), not a Bluetooth device address",
    )

    // ------------------------------------------------------------------ //
    //  Rule 1 — Log calls                                                 //
    // ------------------------------------------------------------------ //

    @Test
    fun logCallsMustNotInterpolateAnAddressOrMeasurementValue() {
        val violations = allSources().flatMap { (path, file, text) ->
            KotlinSourceScanner.analyze(path, text).logCalls.flatMap { call ->
                logCallViolationReasons(call).map { reason ->
                    "$file:$reason${callSnippet(call.span)}"
                }
            }
        }
        assertTrue(
            "Log statements must never print a device address or a measurement value (epic tefal2garmin-gar R1):\n" +
                violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    /**
     * Rule 1/Rule 3 core for one interpolation expression: every reason it
     * trips - an address, a measurement field, a bare sensitive object, a
     * bare reading collection, or a bare `this` (the whole receiver's
     * toString(), which for a reading-bearing object carries every value).
     */
    private fun interpolationViolationReason(expression: String): String? = when {
        addressWord.containsMatchIn(expression) ->
            "an address ($expression)"
        measurementField.containsMatchIn(expression) ->
            "a measurement value ($expression)"
        bareSensitiveName.containsMatchIn(expression.trim()) ->
            "a bare sensitive object ($expression) - log one of its fields or a count instead"
        bareReadingCollection.containsMatchIn(expression) ->
            "a bare reading collection ($expression) - log its .size instead"
        expression.trim() == "this" ->
            "a bare \$this ($expression) - the whole object's toString()"
        else -> null
    }

    /**
     * Rule 1 core, shared with its scanner tests: every reason the given
     * Log call trips, each with the precise line inside the call.
     */
    private fun logCallViolationReasons(call: KotlinSourceScanner.LogCall): List<String> = buildList {
        for (interpolation in call.interpolations) {
            interpolationViolationReason(interpolation.expression)
                ?.let { add("line ${interpolation.line}: interpolates $it") }
        }
        for (operand in call.concatOperands) {
            val trimmed = operand.trim()
            val reason = when {
                addressWord.containsMatchIn(trimmed) ->
                    "an address in a concatenated operand (${trimmed.take(80)})"
                measurementField.containsMatchIn(trimmed) ->
                    "a measurement value in a concatenated operand (${trimmed.take(80)})"
                else -> null
            }
            reason?.let { add("line ${call.span.line}: concatenates $it") }
        }
    }

    // ------------------------------------------------------------------ //
    //  Rule 2 — address in any string template                            //
    // ------------------------------------------------------------------ //

    @Test
    fun noStringTemplateMayInterpolateAnAddressOutsideTheAllowlist() {
        val violations = allSources().flatMap { (path, file, text) ->
            if (path in addressAllowlist) return@flatMap emptyList()
            KotlinSourceScanner.analyze(path, text).interpolations.mapNotNull { interpolation ->
                if (addressWord.containsMatchIn(interpolation.expression)) {
                    "$file:${interpolation.line}: string template interpolates an address " +
                        "(${interpolation.expression}); correlate by source name/id instead"
                } else null
            }
        }
        assertTrue(
            "No string template outside the allowlist may embed a Bluetooth address - " +
                "it would flow into exception messages and logs:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ //
    //  Rule 3 — throwable messages                                        //
    // ------------------------------------------------------------------ //

    /**
     * Rule 3 core, shared with its scanner tests: every reason the given
     * throwable constructor's message trips, each with the precise line.
     */
    private fun throwableViolationReasons(call: KotlinSourceScanner.ThrowableCall): List<String> =
        call.interpolations.mapNotNull { interpolation ->
            interpolationViolationReason(interpolation.expression)
                ?.let { "line ${interpolation.line}: interpolates $it" }
        }

    @Test
    fun throwableMessagesMustNotInterpolateAnAddressOrMeasurementValue() {
        val violations = allSources().flatMap { (path, file, text) ->
            KotlinSourceScanner.analyze(path, text).throwableCalls.flatMap { call ->
                throwableViolationReasons(call).map { reason ->
                    "$file:$reason${callSnippet(call.span)}"
                }
            }
        }
        assertTrue(
            "Exception/Error messages must never embed a device address, a measurement value, " +
                "a whole reading/collection or the whole receiver - they reach the logs verbatim:\n" +
                violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ //
    //  Rule 4 — a caught JSONException never reaches a Log call           //
    // ------------------------------------------------------------------ //

    /** One `catch (name: JSONException) { … }` clause: the caught variable and the lines its body spans (those of its braces included). */
    private data class JsonCatch(val variable: String, val firstLine: Int, val lastLine: Int)

    /** The header of a `catch` clause catching `JSONException` up to its opening brace; the import-qualified type is allowed too. */
    private val jsonCatchClause =
        Regex("\\bcatch\\s*\\(\\s*(?:val\\s+)?([A-Za-z_]\\w*)\\s*:\\s*(?:[\\w.]+\\.)?JSONException\\s*\\)\\s*\\{")

    /**
     * Every `catch` clause of [text] that catches a `JSONException`, located
     * on the comment- and string-masked copy so a brace or a `catch` inside
     * a literal never counts; the line numbers are the file's.
     */
    private fun jsonCatches(text: String): List<JsonCatch> {
        val code = maskStringsAndComments(text)
        return jsonCatchClause.findAll(code).map { match ->
            val open = match.range.last
            val close = matchingBrace(code, open)
            JsonCatch(match.groupValues[1], lineOf(text, open), lineOf(text, close))
        }.toList()
    }

    /** The 1-based line of the character at [offset]. */
    private fun lineOf(text: String, offset: Int): Int = text.substring(0, offset).count { it == '\n' } + 1

    /**
     * Rule 4 core for one Log call inside a `catch` of a `JSONException`:
     * the reason it trips when the caught exception reaches the call as
     * anything but its class name - the throwable argument, a wrapped cause,
     * a concatenated operand or an interpolation of the exception or of its
     * message. `e.javaClass.simpleName` and `e::class.java.simpleName` stay
     * allowed; so does any other throwable.
     */
    private fun caughtJsonExceptionMention(call: KotlinSourceScanner.LogCall, caught: String): String? {
        val notClassName = Regex("\\b${Regex.escape(caught)}\\b(?!\\s*(?:\\.javaClass\\b|::class\\b))")
        call.interpolations.firstOrNull { notClassName.containsMatchIn(it.expression) }
            ?.let { return "line ${it.line}: prints the caught JSONException (${it.expression.trim()})" }
        val operands = maskStringsAndComments(call.span.args)
        return if (notClassName.containsMatchIn(operands)) "line ${call.span.line}: passes the caught JSONException to the Log call" else null
    }

    /**
     * Every reason the `catch (…: JSONException)` clauses of the source at
     * [path] break Rule 4: the Log calls inside each clause's lines that
     * mention its caught exception.
     */
    private fun jsonExceptionLogViolations(path: String, text: String): List<String> {
        val logCalls = KotlinSourceScanner.analyze(path, text).logCalls
        return jsonCatches(text).flatMap { caught ->
            logCalls.filter { it.span.line in caught.firstLine..caught.lastLine }
                .mapNotNull { call -> caughtJsonExceptionMention(call, caught.variable)?.let { "$path:$it${callSnippet(call.span)}" } }
        }
    }

    /**
     * Self-test and source scan in one (security review of 3.5.0): the rule
     * itself on samples - the throwable argument, the wrapped cause and the
     * printed message trip, the class name does not, nor does another
     * exception type - and then every scanned source, where a corrupted
     * state file's reader once logged the `JSONException` itself.
     */
    @Test
    fun `a_json_exception_is_never_passed_to_a_log_call`() {
        fun reasonsFor(src: String) = jsonExceptionLogViolations("t.kt", kt(src))
        listOf(
            """fun f() { try { JSONObject(text) } catch (e: JSONException) { Log.w(TAG, "corrupt", e) } }""",
            """fun f() { try { JSONObject(text) } catch (e: org.json.JSONException) { Log.w(TAG, "corrupt", e) } }""",
            """fun f() { try { JSONObject(text) } catch (e: JSONException) { Log.w(TAG, "corrupt §e") } }""",
            """fun f() { try { JSONObject(text) } catch (e: JSONException) { Log.w(TAG, "corrupt: §{e.message}") } }""",
            """fun f() { try { JSONObject(text) } catch (e: JSONException) { Log.w(TAG, "corrupt: " + e.message) } }""",
            """fun f() { try { JSONObject(text) } catch (e: JSONException) { Log.w(TAG, "corrupt", IllegalStateException(e)) } }""",
        ).forEach { src ->
            assertTrue("the JSONException rule must flag: $src", reasonsFor(src).isNotEmpty())
        }
        listOf(
            """fun f() { try { JSONObject(text) } catch (e: JSONException) { Log.w(TAG, "corrupt: §{e.javaClass.simpleName}") } }""",
            """fun f() { try { JSONObject(text) } catch (e: JSONException) { Log.w(TAG, "corrupt: " + e::class.java.simpleName) } }""",
            """fun f() { try { JSONObject(text) } catch (e: JSONException) { Log.w(TAG, "corrupt") } }""",
            """fun f() { try { JSONObject(text) } catch (e: JSONException) { Log.w(TAG, "corrupt", IOException("x")) } }""",
            """fun f() { try { file.readText() } catch (e: IOException) { Log.w(TAG, "unreadable", e) } }""",
        ).forEach { src ->
            assertTrue("the JSONException rule must not flag: $src", reasonsFor(src).isEmpty())
        }

        val violations = allSources().flatMap { (path, _, text) ->
            jsonExceptionLogViolations(path, text)
        }
        assertTrue(
            "Inside a catch of a JSONException no Log call may pass the exception or its message - " +
                "on Android the message ends with the file's text, which is the readings; log the class name:\n" +
                violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ //
    //  The BpUploaded backstop                                            //
    // ------------------------------------------------------------------ //

    @Test
    fun bpUploadedToStringPrintsCountsNotReadings() {
        val readings = listOf(
            BloodPressureReading(
                timestampEpochSec = 1_782_000_001L,
                systolic = 189,
                diastolic = 93,
                pulse = 61,
                mov = true,
                ihb = false,
                userSlot = 1
            ),
            BloodPressureReading(
                timestampEpochSec = 1_782_000_002L,
                systolic = 147,
                diastolic = 88,
                pulse = 58,
                mov = false,
                ihb = true,
                userSlot = 1
            ),
        )
        val text = UploadOutcome.BpUploaded(readings, listOf("record rejected by Garmin")).toString()
        assertTrue(
            "BpUploaded.toString() must print the confirmed count: $text",
            Regex("\\b2\\b").containsMatchIn(text)
        )
        listOf("189", "147", "93", "88", "61", "58", "systolic", "diastolic", "pulse", "BloodPressureReading")
            .forEach { secret ->
                assertTrue(
                    "BpUploaded.toString() must not print the reading value '$secret': $text",
                    !text.contains(secret)
                )
            }
    }

    // ------------------------------------------------------------------ //
    //  Allowlist hygiene                                                  //
    // ------------------------------------------------------------------ //

    @Test
    fun allowlistEntriesAreStillNeeded() {
        val stale = addressAllowlist.keys.filter { path ->
            val source = allSources().firstOrNull { it.path == path }
                ?: throw AssertionError("allowlisted file not found under the scanned source roots: $path")
            KotlinSourceScanner.analyze(path, source.text).interpolations
                .none { addressWord.containsMatchIn(it.expression) }
        }
        assertTrue(
            "Stale address-allowlist entries (no address template left in them) - remove them: $stale",
            stale.isEmpty()
        )
    }

    // ------------------------------------------------------------------ //
    //  The scanned roots (main / debug / release)                         //
    // ------------------------------------------------------------------ //

    private data class SourceRootSpec(val relativePath: String, val minLogCalls: Int)

    private data class RootSources(val spec: SourceRootSpec, val sources: List<ScannedSource>)

    /**
     * Every build-variant source set this guard scans, each with its own
     * "enough Log calls found" floor. Release carries no Log calls today,
     * so it has no floor - but the root must exist and be scanned.
     */
    private val sourceRootSpecs = listOf(
        SourceRootSpec("src/main/java", minLogCalls = 100),
        SourceRootSpec("src/debug/java", minLogCalls = 5),
        SourceRootSpec("src/release/java", minLogCalls = 0),
    )

    /**
     * Scans every build-variant source set: `app/src/main/java`,
     * `app/src/debug/java` and `app/src/release/java` - R1 holds for debug
     * and release alike. Fails loudly when a root directory is missing or
     * when a root holds fewer Log calls than its floor in
     * [sourceRootSpecs] (the scanner would be broken, not the sources).
     */
    private fun scannedRoots(moduleDir: File): List<RootSources> =
        sourceRootSpecs.map { spec ->
            val dir = File(moduleDir, spec.relativePath)
            if (!dir.isDirectory) {
                fail("source root ${spec.relativePath} not found at $dir - the guard needs every build-variant source set present")
            }
            val sources = scanDir(dir)
            val logCallCount = sources.sumOf { KotlinSourceScanner.analyze(it.path, it.text).logCalls.size }
            if (logCallCount < spec.minLogCalls) {
                fail(
                    "only $logCallCount Log calls found under ${spec.relativePath} " +
                        "(expected at least ${spec.minLogCalls}) - the scanner is broken, not the sources"
                )
            }
            RootSources(spec, sources)
        }

    private fun scanDir(dir: File): List<ScannedSource> =
        dir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") }
            .sortedBy { it.path }
            .map { ScannedSource(it.relativeTo(dir).invariantSeparatorsPath, it, it.readText()) }
            .toList()

    private fun allSources(): List<ScannedSource> =
        scannedRoots(File(requireNotNull(System.getProperty("user.dir")))).flatMap { it.sources }

    @Test
    fun scannedRootsMustExistAndMeetTheirFloors() {
        val module = Files.createTempDirectory("guard-roots").toFile()
        try {
            val main = module.resolve("src/main/java")
            val debug = module.resolve("src/debug/java")
            val release = module.resolve("src/release/java")
            main.mkdirs()
            debug.mkdirs()
            release.mkdirs()
            main.resolve("Big.kt").writeText(
                "fun big() {\n" + (1..100).joinToString("\n") { "Log.i(\"T\", \"line $it\")" } + "\n}"
            )
            debug.resolve("D.kt").writeText(
                "fun d() {\n" + (1..5).joinToString("\n") { "Log.i(\"T\", \"m$it\")" } + "\n}"
            )
            // Release may hold zero Log calls - but it must be scanned:
            release.resolve("R.kt").writeText("val releaseHasNoLogs = true\n")
            assertEquals(
                "all three build-variant roots must be scanned",
                listOf("src/main/java", "src/debug/java", "src/release/java"),
                scannedRoots(module).map { it.spec.relativePath }
            )
            // Below the per-root floor fails loudly:
            debug.resolve("D.kt").writeText("fun d() {\nLog.i(\"T\", \"only one\")\n}\n")
            val floorFailure = runCatching { scannedRoots(module) }.exceptionOrNull()
            assertTrue("the debug floor must be enforced", floorFailure is AssertionError)
            // A missing root directory fails loudly, naming the root:
            debug.resolve("D.kt").writeText(
                "fun d() {\n" + (1..5).joinToString("\n") { "Log.i(\"T\", \"m$it\")" } + "\n}"
            )
            release.deleteRecursively()
            val missingFailure = runCatching { scannedRoots(module) }.exceptionOrNull()
            assertTrue("a missing root must fail loudly", missingFailure is AssertionError)
            assertTrue(
                "the failure must name the missing root",
                missingFailure?.message?.contains("src/release/java") == true
            )
        } finally {
            module.deleteRecursively()
        }
    }

    // ------------------------------------------------------------------ //
    //  Scanner tests - the lexer must stay honest                         //
    // ------------------------------------------------------------------ //

    /** `§` stands in for `$` so these snippets survive the Kotlin compiler of this test itself. */
    private fun kt(snippet: String) = snippet.replace('§', '$')

    @Test
    fun scannerReadsMultiLineLogCallsWithNestedParensAndBraces() {
        val src = kt(
            """
            fun f() {
                Log.i(
                    TAG,
                    "read §{source.name}: §{list.map { it(1) }.size} new (of §{total})"
                )
            }
            """.trimIndent()
        )
        val analysis = KotlinSourceScanner.analyze("t.kt", src)
        val call = analysis.logCalls.single()
        assertEquals(
            listOf("source.name", "list.map { it(1) }.size", "total"),
            call.interpolations.map { it.expression }
        )
    }

    @Test
    fun scannerHandlesEscapedQuotesAndPlainDollarNameInterpolation() {
        val src = kt("""Log.w(TAG, "device \"§{device.address}\" at §place")""")
        val analysis = KotlinSourceScanner.analyze("t.kt", src)
        assertEquals(
            listOf("device.address", "place"),
            analysis.logCalls.single().interpolations.map { it.expression }
        )
    }

    @Test
    fun scannerSplitsPlainDollarTemplateAtTheIdentifier() {
        // Kotlin's simple template ends at the identifier: `up $source.name`
        // prints the whole `source` object's toString() followed by the
        // literal text `.name` - so the expression is `source`, and the
        // `.name` tail is literal text captured for the address and
        // measurement-field rules.
        val src = kt("""Log.i(TAG, "up §source.name done §count.name")""")
        val analysis = KotlinSourceScanner.analyze("t.kt", src)
        assertEquals(
            listOf("source", ".name", "count", ".name"),
            analysis.logCalls.single().interpolations.map { it.expression }
        )
    }

    @Test
    fun scannerSkipsComments() {
        val src = kt(
            """
            // Log.w(TAG, "leak §address")
            /* Log.d(TAG, "leak §{device.address}") */
            val ok = 1
            """.trimIndent()
        )
        val analysis = KotlinSourceScanner.analyze("t.kt", src)
        assertTrue("comments must not be scanned", analysis.logCalls.isEmpty())
        assertTrue(analysis.interpolations.isEmpty())
    }

    @Test
    fun scannerReadsRawStrings() {
        val src = kt("""Log.d(TAG, """ + "\"\"\"" + """payload §{payload.size} bytes""" + "\"\"\"" + """)""")
        val analysis = KotlinSourceScanner.analyze("t.kt", src)
        assertEquals(listOf("payload.size"), analysis.logCalls.single().interpolations.map { it.expression })
    }

    @Test
    fun scannerFindsThrowableConstructors() {
        val src = kt("""throw ExampleException("connectGatt failed for §{device.address}")""")
        val analysis = KotlinSourceScanner.analyze("t.kt", src)
        assertEquals(
            listOf("device.address"),
            analysis.throwableCalls.single().interpolations.map { it.expression }
        )
    }

    @Test
    fun throwableRuleFlagsBareObjectsCollectionsAndThisButNotCounts() {
        fun reasonsFor(src: String) =
            KotlinSourceScanner.analyze("t.kt", kt(src)).throwableCalls
                .flatMap { throwableViolationReasons(it) }
        // A bare collection or receiver in a message prints every reading /
        // the whole object's toString():
        listOf(
            """throw ExampleException("read pass died: §readings")""",
            """throw ExampleException("read pass died: §{readings}")""",
            """throw ExampleException("confirm failed: §confirmedRecords")""",
            """throw ExampleError("state: §this")""",
            """throw ExampleError("state: §{this}")""",
        ).forEach { src ->
            assertTrue("the throwable rule must flag: $src", reasonsFor(src).isNotEmpty())
        }
        // Counts and member accesses stay allowed:
        listOf(
            """throw ExampleException("read pass died: §{readings.size}")""",
            """throw ExampleException("no key for §{source.name}")""",
            """throw ExampleException("slot §{record.userSlot} rejected")""",
        ).forEach { src ->
            assertTrue("the throwable rule must not flag: $src", reasonsFor(src).isEmpty())
        }
    }

    @Test
    fun scannerDoesNotMistakeOtherCallsForLogCalls() {
        val src = kt("""logger.log(TAG, "not a Log call §address")""")
        val analysis = KotlinSourceScanner.analyze("t.kt", src)
        assertTrue(analysis.logCalls.isEmpty())
    }

    @Test
    fun measurementFieldRuleCoversTheWeighInModelFields() {
        // Every measurement value of the domain models trips, renames included:
        listOf(
            "it.systolic",
            "reading.systolicMmHg",
            "reading.diastolicMmHg",
            "it.pulseBpm",
            "it.heartRateBpm",
            "weighIn.heightMeters",
            "profile.height",
            "hero.weightKg",
            "weighIn.percentFat",
            "weighIn.bmi",
            "record.boneMassKg",
            "record.leanBodyMassKg",
            "record.bodyWaterPercent",
            "weighIn.basalMetabolicRateKcal",
            "entry.volumeMl",
            "log.valueMl",
            "stats.waterMassKg",
        ).forEach { expression ->
            assertTrue(
                "the measurement field rule must flag $expression",
                measurementField.containsMatchIn(expression)
            )
        }
        // ...while look-alikes that carry no measurement value stay allowed:
        listOf(
            "result.pulselessCount",
            "snapshot.hydrationGranted",
        ).forEach { expression ->
            assertTrue(
                "the measurement field rule must not flag $expression",
                !measurementField.containsMatchIn(expression)
            )
        }
    }

    // ------------------------------------------------------------------ //
    //  The reverse export's fields (epic tefal2garmin-reverse-export, R11) //
    // ------------------------------------------------------------------ //

    /**
     * Catches a Garmin night's or a rate's value reaching a log through the
     * field names, prefixes included. The first three are the PRODUCTION
     * names `ReverseRecordMapper` reads; the rest are invented renames -
     * which on their own proved nothing (RS-4 review: `averageSpo2Percent`
     * matched no rule while `oxygenSaturation` did). The proof against
     * renaming is [every_reverse_export_property_is_covered_by_the_log_guard].
     */
    @Test
    fun `reverse_measurement_fields_trip_the_guard`() {
        fun reasonsFor(logCallSource: String) =
            KotlinSourceScanner.analyze("t.kt", kt(logCallSource)).logCalls
                .flatMap { logCallViolationReasons(it) }
        // Every field the reverse export parses trips, renamed units included:
        listOf(
            "night.averageSpo2Percent",
            "night.averageRespirationRate",
            "night.skinTempDeviationC",
            "night.sleepStartEpochMs",
            "night.sleepEndEpochMs",
            "night.lastNightAvgMillis",
            "estimate.vo2Max",
            "night.hrv",
            "night.rmssd",
            "night.spo2",
            "night.oxygenSaturation",
            "night.respiratoryRate",
            "night.respiration",
            "night.lastNightAvgHrv",
            "night.temperature",
            "night.percentage",
            "night.rate",
            "night.delta",
            "night.baseline",
        ).forEach { expression ->
            assertTrue("the measurement field rule must flag $expression", measurementField.containsMatchIn(expression))
        }
        // ...and through the Log rule itself:
        listOf(
            """Log.d(TAG, "hrv §{night.lastNightAvgHrv}")""",
            """Log.d(TAG, "spo2 §{night.oxygenSaturation}")""",
            """Log.d(TAG, "spo2 §{night.averageSpo2Percent}")""",
            """Log.d(TAG, "breaths §{night.averageRespirationRate}")""",
            """Log.d(TAG, "pct §{night.percentage} rate §{night.rate}")""",
            """Log.d(TAG, "deviation " + night.skinTempDeviationC)""",
        ).forEach { src ->
            assertTrue("the Log rule must flag: $src", reasonsFor(src).isNotEmpty())
        }
    }

    /**
     * Catches the stem rule sliding back to the dot (the RS-4 review:
     * `averageSpo2Percent` carried the stem `spo2` and `averageRespirationRate`
     * carried `respir` and `rate`, yet neither matched a rule anchored at the
     * dot) - a stem counts wherever it starts a word of the member name:
     * right after the dot, after an underscore or at a camel-case hump.
     * ...while the same letters inside an ordinary word stay allowed: `rate`
     * is a rate and a `...Rate`, never a `generated`, `operating`,
     * `integrated` or `moderate`. A call whose name carries a stem trips
     * like a field (`facade.syncHydration()`): the pass's result object is
     * never printed, its counts are.
     */
    @Test
    fun `measurement_stems_match_at_a_word_start_only`() {
        listOf(
            "night.averageSpo2Percent",
            "night.averageRespirationRate",
            "reading.restingHeartRate",
            "night.sleepStartEpochMs",
            "stats.HEART_RATE",
            "it.systolicMmHg",
            "x.lastNightAvgMillis",
            "facade.syncHydration()",
        ).forEach { expression ->
            assertTrue("the measurement field rule must flag $expression", measurementField.containsMatchIn(expression))
        }
        listOf(
            "task.generated",
            "task.generatedAt",
            "mode.operating",
            "result.integrated",
            "report.moderate",
            "report.accurate",
            "parts.separate",
            "result.pulselessCount",
            "snapshot.hydrationGranted",
        ).forEach { expression ->
            assertTrue("the measurement field rule must not flag $expression", !measurementField.containsMatchIn(expression))
        }
    }

    // ------------------------------------------------------------------ //
    //  Proof against renaming: every property of the reverse export      //
    // ------------------------------------------------------------------ //

    /** The production sources whose declared properties the Log rule must answer for. */
    private val reverseExportSources = listOf(
        "com/zamotkin/extrahealthgarmin/garmin/wellness/GarminSleepNight.kt",
        "com/zamotkin/extrahealthgarmin/garmin/wellness/GarminHrvDaily.kt",
        "com/zamotkin/extrahealthgarmin/garmin/wellness/GarminVo2MaxDaily.kt",
        "com/zamotkin/extrahealthgarmin/health/ReverseRecordMapper.kt",
        "com/zamotkin/extrahealthgarmin/health/ReverseSyncState.kt",
    )

    /**
     * The declared properties of the reverse export that carry no measurement
     * value - the only ones the Log rule may let through. Every entry names
     * its reason; a value field is never listed here, it gets a stem in
     * [measurementField] instead.
     */
    private val reverseExportNonValueProperties: Map<String, String> = mapOf(
        // The local day a value is filed under - a date (a_bare_night_trips_the_guard pins it allowed):
        "calendarDate" to "the local day a value is filed under",
        // A switch or an enum constant - not a number:
        "enabled" to "the master switch",
        "sport" to "the sport an estimate belongs to (an enum)",
        "status" to "how a metric ended (an enum)",
        "id" to "Garmin's name of a sport (an enum's own text)",
        // Counts of records handed over:
        "written" to "records handed to Health Connect this pass - a count",
        "writtenTotal" to "records handed over in total - a count",
        // Value-free by contract (ReverseMetricOutcome / ReverseMetricStats):
        "detail" to "a failure's reason - a remote's reason, a class name or a keys-only digest, never a value",
        "lastError" to "the last failure's status and value-free reason",
        "lastDigest" to "a keys-only digest of the last schema mismatch",
        // When a pass ran - bookkeeping time, not a measurement:
        "lastPassEpochMs" to "when the last pass ran",
        "lastSuccessEpochMs" to "when a metric last succeeded",
        // The switches and the bookkeeping maps - dates, switches and the stats above:
        "metrics" to "the set of switched-on metrics",
        "anchors" to "per metric the newest calendar date requested",
        "journal" to "per metric the calendar dates fully handled",
        "stats" to "per metric the cumulative figures above",
        // Constants that are not data:
        "GARMIN_WATCH" to "the Device every record is attributed to",
        "ID_DATE" to "a date formatter",
        "lock" to "the store's own lock",
        "file" to "the state file the store reads and writes",
    )

    /**
     * Proof against renaming (RS-4 review): every property the reverse
     * export declares - the parsed Garmin values, everything the mapper and
     * the state carry - is read from the production sources and pushed
     * through the Log rule itself as `Log.d(TAG, "value ${x.<name>}")`. Each
     * one must trip unless it is one of the declared non-value properties
     * ([reverseExportNonValueProperties]), and each listed non-value property
     * must still exist. A renamed or added value field therefore fails here
     * until [measurementField] covers it - the invented names of
     * `reverse_measurement_fields_trip_the_guard` alone proved nothing.
     */
    @Test
    fun `every_reverse_export_property_is_covered_by_the_log_guard`() {
        val moduleDir = File(requireNotNull(System.getProperty("user.dir")))
        val names = reverseExportSources.flatMap { path ->
            val source = moduleDir.resolve("src/main/java").resolve(path)
            assertTrue("reverse export source not found: $path", source.isFile)
            declaredPropertyNames(source.readText())
        }.toSet()
        assertTrue("the extractor is broken, not the sources: only ${names.size} properties found", names.size >= 25)

        val uncovered = names.filter { name ->
            KotlinSourceScanner.analyze("t.kt", kt("""Log.d(TAG, "value §{x.$name}")"""))
                .logCalls.none { logCallViolationReasons(it).isNotEmpty() }
        } - reverseExportNonValueProperties.keys
        assertTrue(
            "the Log rule must reject these reverse-export properties (a value field gets a stem, " +
                "a non-value one a reason in reverseExportNonValueProperties): $uncovered",
            uncovered.isEmpty()
        )
        val stale = reverseExportNonValueProperties.keys - names
        assertTrue("stale non-value entries (no such property is declared any more) - remove them: $stale", stale.isEmpty())
    }

    /** Pins the extractor the proof above relies on: declarations are properties, function locals and `const` literals are not. */
    @Test
    fun `property_extractor_reads_declarations_not_locals_or_constants`() {
        val source = kt(
            """
            const val TOP_LEVEL_LIMIT = 400
            // An expression-bodied function has no brace of its own - the class after it must still be read:
            fun expressionBodied() = 1
            class Demo(val fromConstructor: Double?, private val cached: Double = 0.0) {
                companion object {
                    const val KEY_NAME = "dailySleepDTO"
                    val other = 2
                }
                init { val inInit = 1 }
                fun block(p: Int): Int {
                    val local = p
                    return run { val nested = local + 1; nested }
                }
                fun withLambda(p: Int): Int = p.let { val inLambda = it; inLambda }
                val byWhen = when { true -> 1; else -> 2 }
                val byTry = try { 1 } catch (e: Exception) { val inCatch = 2; inCatch }
            }
            object Solo {
                // A comment or a string naming a val or a brace is neither:
                /* val notAProperty } */
                val alone = "val notAProperty {"
                fun f() { val inside = 2 }
            }
            """.trimIndent()
        )
        assertEquals(
            setOf("fromConstructor", "cached", "other", "byWhen", "byTry", "alone"),
            declaredPropertyNames(source)
        )
    }

    /**
     * Every property declared in [source]: `val`/`var` in a class or object
     * header and body, private ones included - never a function's local
     * (every brace block that does not open a class, object or interface
     * body is blanked whole, so `val rate = night.…` inside a mapper function
     * is not mistaken for a property) and never a `const` (a literal - a JSON
     * key name, a tag, a limit - which cannot carry a Garmin value).
     */
    private fun declaredPropertyNames(source: String): Set<String> {
        val code = maskStringsAndComments(source)
        val kept = code.toCharArray()
        var i = 0
        while (i < code.length) {
            if (code[i] == '{') {
                val close = matchingBrace(code, i)
                if (opensClassBody(code, i)) {
                    i++
                } else {
                    (i..close).forEach { kept[it] = ' ' }
                    i = close + 1
                }
            } else {
                i++
            }
        }
        return Regex("(?<!const )\\b(?:val|var)\\s+([A-Za-z_]\\w*)")
            .findAll(String(kept))
            .map { it.groupValues[1] }
            .toSet()
    }

    /**
     * Whether the brace at [open] opens a class, object or interface body:
     * the declaration that owns the brace starts after the previous brace or
     * `fun` keyword (an expression-bodied function has no brace of its own),
     * and that header must name a class, object or interface and no function.
     */
    private fun opensClassBody(code: String, open: Int): Boolean {
        val since = maxOf(
            code.lastIndexOf('{', open - 1),
            code.lastIndexOf('}', open - 1),
            Regex("\\bfun\\b").findAll(code.substring(0, open)).lastOrNull()?.range?.first ?: -1,
        ) + 1
        val header = code.substring(since, open)
        return Regex("\\b(class|object|interface)\\b").containsMatchIn(header) && !Regex("\\bfun\\b").containsMatchIn(header)
    }

    /** The index of the `}` closing the `{` at [open]; the sources are balanced, anything else is the extractor's bug. */
    private fun matchingBrace(code: String, open: Int): Int {
        var depth = 0
        for (j in open until code.length) {
            when (code[j]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return j
            }
        }
        fail("unbalanced braces at offset $open")
        throw AssertionError()
    }

    /** [source] with every string literal and comment reduced to spaces (line breaks kept), so braces and keywords inside them never count. */
    private fun maskStringsAndComments(source: String): String {
        val masked = source.toCharArray()
        fun blank(from: Int, to: Int) {
            for (k in from until to) if (masked[k] != '\n') masked[k] = ' '
        }
        var i = 0
        while (i < source.length) {
            val start = i
            val isLiteral = when {
                source.startsWith("//", i) -> {
                    i = source.indexOf('\n', i).let { if (it == -1) source.length else it }
                    true
                }
                source.startsWith("/*", i) -> {
                    var depth = 0
                    do {
                        when {
                            source.startsWith("/*", i) -> { depth++; i += 2 }
                            source.startsWith("*/", i) -> { depth--; i += 2 }
                            else -> i++
                        }
                    } while (depth > 0 && i < source.length)
                    true
                }
                source[i] == '"' -> {
                    val raw = source.startsWith("\"\"\"", i)
                    i += if (raw) 3 else 1
                    while (i < source.length) {
                        if (!raw && source[i] == '\\') {
                            i += 2
                        } else if (raw && source.startsWith("\"\"\"", i)) {
                            i += 3
                            break
                        } else if (!raw && source[i] == '"') {
                            i++
                            break
                        } else {
                            i++
                        }
                    }
                    true
                }
                source[i] == '\'' -> {
                    i++
                    while (i < source.length && source[i] != '\'' && source[i] != '\n') {
                        i += if (source[i] == '\\') 2 else 1
                    }
                    i++
                    true
                }
                else -> {
                    i++
                    false
                }
            }
            if (isLiteral) blank(start, i)
        }
        return String(masked)
    }

    /** Catches a whole parsed night printed through its data class toString(), which carries every value. */
    @Test
    fun `a_bare_night_trips_the_guard`() {
        fun reasonsFor(logCallSource: String) =
            KotlinSourceScanner.analyze("t.kt", kt(logCallSource)).logCalls
                .flatMap { logCallViolationReasons(it) }
        assertTrue("a bare night is a sensitive object", bareSensitiveName.containsMatchIn("night"))
        assertTrue("a bare nights collection is a sensitive object", bareSensitiveName.containsMatchIn("nights"))
        listOf(
            """Log.i(TAG, "night §night")""",
            """Log.i(TAG, "night §{night}")""",
            """Log.i(TAG, "nights §nights")""",
        ).forEach { src ->
            assertTrue("the bare-name rule must flag: $src", reasonsFor(src).isNotEmpty())
        }
        // ...and a bare night in a throwable message (it reaches the logs verbatim):
        val throwable = KotlinSourceScanner.analyze("t.kt", kt("""throw ExampleException("nights: §nights")""")).throwableCalls
        assertTrue("the throwable rule must flag a bare night", throwableViolationReasons(throwable.single()).isNotEmpty())
        // A member access that is not a measurement stays allowed:
        listOf(
            """Log.i(TAG, "night §{night.calendarDate}")""",
            """Log.i(TAG, "nights §{nights.size}")""",
            """Log.i(TAG, "lastNight §{lastPassEpochMs}")""",
        ).forEach { src ->
            assertTrue("the bare-name rule must not flag: $src", reasonsFor(src).isEmpty())
        }
    }

    /** Catches the guard forbidding the one form the export IS allowed to log: status names and counts. */
    @Test
    fun `summaries_and_counts_stay_allowed`() {
        fun reasonsFor(logCallSource: String) =
            KotlinSourceScanner.analyze("t.kt", kt(logCallSource)).logCalls
                .flatMap { logCallViolationReasons(it) }
        listOf(
            """Log.d(TAG, "Reverse export pass: §{result.summary()}")""",
            """Log.d(TAG, "Reverse export pass: §summary")""",
            """Log.d(TAG, "HRV=OK(§{outcome.written}), SPO2=§{outcome.status.name}")""",
            """Log.w(TAG, "The gate for §{metric.name} failed: §{e.javaClass.simpleName}")""",
            """Log.w(TAG, "The reverse export pass failed: §{e.javaClass.simpleName}")""",
            """Log.i(TAG, "pass §{result.passEpochMs}")""",
            """Log.i(TAG, "pass " + result.passEpochMs)""",
        ).forEach { src ->
            assertTrue("counts, status names and summaries must stay allowed: $src", reasonsFor(src).isEmpty())
        }
    }

    @Test
    fun logCallRuleFlagsBareSensitiveNamesButNotMemberAccess() {
        fun reasonsFor(logCallSource: String) =
            KotlinSourceScanner.analyze("t.kt", kt(logCallSource)).logCalls
                .flatMap { logCallViolationReasons(it) }
        // Whole objects whose toString() carries values or an address trip:
        listOf(
            """Log.i(TAG, "up §source")""",
            """Log.i(TAG, "up §{device}")""",
            """Log.i(TAG, "n §reading")""",
            """Log.i(TAG, "n §record")""",
            """Log.i(TAG, "n §measurement")""",
            """Log.i(TAG, "n §weighIn")""",
            """Log.i(TAG, "n §entity")""",
            """Log.i(TAG, "state §this")""",
            """Log.i(TAG, "state §{this}")""",
        ).forEach { src ->
            assertTrue("the bare-name rule must flag: $src", reasonsFor(src).isNotEmpty())
        }
        // Member accesses and unrelated names stay allowed:
        listOf(
            """Log.i(TAG, "up §{source.name}")""",
            """Log.i(TAG, "n §{records.size}")""",
            """Log.i(TAG, "n §place")""",
            """Log.i(TAG, "n §{it.source}")""",
            """Log.i(TAG, "n §sourcesCount")""",
        ).forEach { src ->
            assertTrue("the bare-name rule must not flag: $src", reasonsFor(src).isEmpty())
        }
    }

    @Test
    fun logCallRuleFlagsPlainDollarWholeObjectButNotBracedMemberAccess() {
        fun reasonsFor(logCallSource: String) =
            KotlinSourceScanner.analyze("t.kt", kt(logCallSource)).logCalls
                .flatMap { logCallViolationReasons(it) }
        // `$source.name` ends the template at the identifier - the whole
        // `source` object's toString() is printed - while `${source.name}`
        // prints only the field and `$count.name` interpolates an
        // unrelated identifier:
        assertTrue(
            "the plain-\$ rule must flag: Log.i(TAG, \"up \$source.name\")",
            reasonsFor("""Log.i(TAG, "up §source.name")""").isNotEmpty()
        )
        assertTrue(
            "the braced member access must stay allowed",
            reasonsFor("""Log.i(TAG, "up §{source.name}")""").isEmpty()
        )
        assertTrue(
            "an unrelated plain-\$ identifier with a literal tail must stay allowed",
            reasonsFor("""Log.i(TAG, "up §count.name")""").isEmpty()
        )
    }

    @Test
    fun logCallRuleFlagsConcatenatedAddressAndMeasurementOperands() {
        fun reasonsFor(logCallSource: String) =
            KotlinSourceScanner.analyze("t.kt", kt(logCallSource)).logCalls
                .flatMap { logCallViolationReasons(it) }
        assertTrue(
            "the concat rule must flag an address operand",
            reasonsFor("""Log.i(TAG, "dev " + device.address)""").isNotEmpty()
        )
        assertTrue(
            "the concat rule must flag a measurement operand",
            reasonsFor("""Log.w(TAG, "w " + reading.weightKg)""").isNotEmpty()
        )
        assertTrue(
            "the concat rule must not flag counts or plain literals",
            reasonsFor("""Log.i(TAG, "n " + ready.size + " ok")""").isEmpty()
        )
    }

    @Test
    fun scannerMasksStringLiteralsAndInterpsInConcatOperands() {
        val withLiteral = KotlinSourceScanner.analyze(
            "t.kt",
            kt("""Log.i(TAG, "dev " + device.address)""")
        ).logCalls.single()
        assertEquals(2, withLiteral.concatOperands.size)
        assertTrue(
            "the code operand must survive masking: ${withLiteral.concatOperands}",
            withLiteral.concatOperands.last().contains("device.address")
        )
        assertTrue(
            "the literal operand must be masked: ${withLiteral.concatOperands}",
            !withLiteral.concatOperands.first().contains("address")
        )
        // A `+` inside an interpolation is arithmetic, not message concatenation:
        val withInterpPlus = KotlinSourceScanner.analyze(
            "t.kt",
            kt("""Log.i(TAG, "attempt §{index + 1} of §total")""")
        ).logCalls.single()
        assertEquals(1, withInterpPlus.concatOperands.size)
    }

    @Test
    fun ruleRegexesRespectWordBoundaries() {
        // `dialog` must not read as `dia`, `.pulselessCount` must not read as `.pulse`,
        // and a collection followed by .size is a count, not a leak.
        assertTrue(!addressWord.containsMatchIn("dialogTitle"))
        assertTrue(!addressWord.containsMatchIn("machine"))
        assertTrue(!measurementField.containsMatchIn("result.pulselessCount"))
        assertTrue(!measurementField.containsMatchIn("snapshot.hydrationGranted"))
        assertTrue(!bareReadingCollection.containsMatchIn("result.records.size"))
        assertTrue(!bareReadingCollection.containsMatchIn("newRecords"))
        // a bare-name member access is a field, not a whole object:
        assertTrue(!bareSensitiveName.containsMatchIn("source.name"))
        assertTrue(!bareSensitiveName.containsMatchIn("sourcesCount"))
        // ...while the real leaks still trip:
        assertTrue(addressWord.containsMatchIn("device.address"))
        assertTrue(measurementField.containsMatchIn("it.systolic"))
        assertTrue(bareReadingCollection.containsMatchIn("outcome.records"))
        assertTrue(bareReadingCollection.containsMatchIn("confirmedRecords"))
        assertTrue(bareSensitiveName.containsMatchIn("source"))
        assertTrue(bareSensitiveName.containsMatchIn("devices"))
    }

    // ------------------------------------------------------------------ //
    //  Source loading                                                     //
    // ------------------------------------------------------------------ //

    private data class ScannedSource(val path: String, val file: File, val text: String)

    private fun callSnippet(call: KotlinSourceScanner.CallSpan): String =
        " in: " + call.args.replace('\n', ' ').take(100)
}

/**
 * Minimal single-pass Kotlin source scanner (plain text, no compiler):
 * finds `Log.[vdiwe](..)` call spans, `XxxException(`/`XxxError(`
 * constructor spans and every string-template interpolation (`${..}` and
 * `$name`), coping with multi-line calls, nested parentheses and braces
 * inside `${ .. }`, escaped quotes, raw strings and comments. Conservative
 * by design: anything not recognized as a string literal or a comment is
 * scanned as code, so an interpolation is never missed, only (harmlessly)
 * over-reported.
 *
 * For every Log call the scanner also reports the message's `+`-concatenation
 * operands with string literals and interpolation contents masked out
 * ([LogCall.concatOperands]) - the rules check those operands for addresses
 * and measurement fields the interpolation scan cannot see.
 */
internal object KotlinSourceScanner {

    data class CallSpan(val file: String, val line: Int, val args: String)

    data class Interpolation(val file: String, val line: Int, val expression: String)

    data class LogCall(
        val span: CallSpan,
        val concatOperands: List<String>,
        val interpolations: List<Interpolation>,
    )

    data class ThrowableCall(val span: CallSpan, val interpolations: List<Interpolation>)

    data class Analysis(
        val logCalls: List<LogCall>,
        val throwableCalls: List<ThrowableCall>,
        val interpolations: List<Interpolation>,
    )

    private val logCallName = Regex("(?:^|\\.)Log\\.[vdiwe]$")

    private const val LOG = 0
    private const val THROWABLE = 1

    private class Span(val kind: Int, val start: Int, var depth: Int) {
        /**
         * Code-level characters seen inside the span; string literals and
         * interpolation contents are masked to spaces, so the rules can
         * split the message on `+` and check the code operands only.
         */
        val code = StringBuilder()
    }

    private sealed class Ctx {
        object Code : Ctx()
        class Interp(var depth: Int, val exprStart: Int) : Ctx()
        class Str(val raw: Boolean) : Ctx()
    }

    private class LogSpanRecord(val range: IntRange, val code: String)

    private class Scanned(
        val interpolations: MutableList<Pair<Int, String>>,
        val logSpans: MutableList<LogSpanRecord>,
        val throwableSpans: MutableList<IntRange>,
    )

    fun analyze(file: String, source: String): Analysis {
        val scanned = scan(source)
        val starts = lineStarts(source)
        val interpolations = scanned.interpolations.map { (offset, expression) ->
            Interpolation(file, lineAt(starts, offset), expression)
        }
        fun inSpan(span: IntRange) =
            scanned.interpolations.filter { it.first > span.first && it.first < span.last }
                .map { (offset, expression) -> Interpolation(file, lineAt(starts, offset), expression) }
        return Analysis(
            logCalls = scanned.logSpans.map { span ->
                LogCall(
                    CallSpan(file, lineAt(starts, span.range.first), source.substring(span.range.first + 1, span.range.last)),
                    span.code.split('+'),
                    inSpan(span.range)
                )
            },
            throwableCalls = scanned.throwableSpans.map { span ->
                ThrowableCall(
                    CallSpan(file, lineAt(starts, span.first), source.substring(span.first + 1, span.last)),
                    inSpan(span)
                )
            },
            interpolations = interpolations,
        )
    }

    // ------------------------------------------------------------------ //
    //  The lexer                                                          //
    // ------------------------------------------------------------------ //

    private fun scan(source: String): Scanned {
        val scanned = Scanned(ArrayList(), ArrayList(), ArrayList())
        val ctx = ArrayDeque<Ctx>().apply { addLast(Ctx.Code) }
        val openSpans = ArrayDeque<Span>()
        val token = StringBuilder()
        var i = 0
        val n = source.length
        while (i < n) {
            val top = ctx.last()
            var consumed = 1
            // Inside a Log span: keep the code-level argument text (string
            // literals and interpolation contents become spaces) so the
            // `+`-concatenation operands can be checked by the rules.
            val openLogSpan = openSpans.lastOrNull()
            if (openLogSpan != null && openLogSpan.kind == LOG) {
                openLogSpan.code.append(if (top is Ctx.Code) source[i] else ' ')
            }
            when (top) {
                is Ctx.Str -> when {
                    // Escaped character (only meaningful in non-raw strings; in raw
                    // strings a backslash is literal text, so it is consumed alone).
                    !top.raw && source[i] == '\\' -> consumed = 2
                    top.raw && source.startsWith("\"\"\"", i) -> {
                        ctx.removeLast(); consumed = 3; token.clear()
                    }
                    !top.raw && source[i] == '"' -> {
                        ctx.removeLast(); token.clear()
                    }
                    source[i] == '$' && i + 1 < n && source[i + 1] == '{' -> {
                        ctx.addLast(Ctx.Interp(1, i + 2)); consumed = 2
                    }
                    source[i] == '$' && i + 1 < n && isIdentifierStart(source[i + 1]) -> {
                        // Kotlin's simple template ends at the identifier:
                        // `$source.name` interpolates `source` and then prints
                        // the literal text `.name` - i.e. the whole object's
                        // toString() plus that tail. The expression is
                        // therefore the identifier alone; a following
                        // `.member` chain is captured as its own interpolation
                        // entry so the address and measurement-field rules
                        // still see the literal text.
                        var end = i + 2
                        while (end < n && isIdentifierChar(source[end])) end++
                        scanned.interpolations.add(i to source.substring(i + 1, end))
                        var tail = end
                        while (tail < n && source[tail] == '.' && tail + 1 < n && isIdentifierChar(source[tail + 1])) {
                            tail++
                            while (tail < n && isIdentifierChar(source[tail])) tail++
                        }
                        if (tail > end) {
                            scanned.interpolations.add(end to source.substring(end, tail))
                        }
                        consumed = tail - i
                    }
                }
                else -> when {
                    source.startsWith("//", i) -> {
                        val newline = source.indexOf('\n', i)
                        i = if (newline == -1) n else newline
                        token.clear()
                        continue
                    }
                    source.startsWith("/*", i) -> {
                        var depth = 1
                        var j = i + 2
                        while (j < n && depth > 0) {
                            when {
                                source.startsWith("/*", j) -> { depth++; j += 2 }
                                source.startsWith("*/", j) -> { depth--; j += 2 }
                                else -> j++
                            }
                        }
                        i = j
                        token.clear()
                        continue
                    }
                    source[i] == '"' -> {
                        val raw = source.startsWith("\"\"\"", i)
                        ctx.addLast(Ctx.Str(raw))
                        consumed = if (raw) 3 else 1
                        token.clear()
                    }
                    source[i] == '\'' -> {
                        var j = i + 1
                        while (j < n) {
                            if (source[j] == '\\') j += 2
                            else if (source[j] == '\'') { j++; break }
                            else j++
                        }
                        i = j
                        token.clear()
                        continue
                    }
                    source[i] == '(' -> {
                        val name = token.toString()
                        val isLog = logCallName.containsMatchIn(name)
                        val isThrowable = !isLog && name.isNotEmpty() &&
                            (name.endsWith("Exception") || name.endsWith("Error"))
                        when {
                            isLog -> openSpans.addLast(Span(LOG, i, 1))
                            isThrowable -> openSpans.addLast(Span(THROWABLE, i, 1))
                            openSpans.isNotEmpty() -> openSpans.last().depth++
                        }
                        token.clear()
                    }
                    source[i] == ')' -> {
                        val span = openSpans.lastOrNull()
                        if (span != null && --span.depth == 0) {
                            openSpans.removeLast()
                            if (span.kind == LOG) {
                                scanned.logSpans.add(LogSpanRecord(span.start..i, span.code.toString()))
                            } else {
                                scanned.throwableSpans.add(span.start..i)
                            }
                        }
                        token.clear()
                    }
                    top is Ctx.Interp && source[i] == '{' -> top.depth++
                    top is Ctx.Interp && source[i] == '}' -> {
                        top.depth--
                        if (top.depth == 0) {
                            scanned.interpolations.add(top.exprStart to source.substring(top.exprStart, i))
                            ctx.removeLast()
                            token.clear()
                        }
                    }
                    isIdentifierPart(source[i]) -> token.append(source[i])
                    else -> token.clear()
                }
            }
            i += consumed
        }
        return scanned
    }

    private fun isIdentifierStart(c: Char) = c == '_' || c in 'a'..'z' || c in 'A'..'Z'

    /**
     * Identifier characters WITHOUT the dot: what a plain-`$` simple
     * template may interpolate. (`.` stays in [isIdentifierPart] only for
     * the `Log.i` call-name token accumulation.)
     */
    private fun isIdentifierChar(c: Char) = isIdentifierStart(c) || c in '0'..'9'

    private fun isIdentifierPart(c: Char) = isIdentifierStart(c) || c in '0'..'9' || c == '.'

    private fun lineStarts(source: String): IntArray {
        val starts = ArrayList<Int>()
        starts.add(0)
        var idx = source.indexOf('\n')
        while (idx != -1) {
            starts.add(idx + 1)
            idx = source.indexOf('\n', idx + 1)
        }
        return starts.toIntArray()
    }

    private fun lineAt(starts: IntArray, offset: Int): Int {
        var lo = 0
        var hi = starts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (starts[mid] <= offset) lo = mid else hi = mid - 1
        }
        return lo + 1
    }
}
