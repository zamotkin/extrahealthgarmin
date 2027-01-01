package com.zamotkin.extrahealthgarmin

import com.zamotkin.extrahealthgarmin.data.UploadOutcome
import com.zamotkin.extrahealthgarmin.omron.BloodPressureReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Guard test of epic tefal2garmin-gar (release 3.4.0), requirement R1: no
 * log statement in ANY build variant may print a Bluetooth device address
 * or a measurement value (blood pressure, body height) — readings are
 * logged as counts. Release builds strip nothing (minify keeps Log calls),
 * so the rules below hold for debug and release alike.
 *
 * Plain JUnit on purpose (the module's unit tests run with
 * `returnDefaultValues = true`, no Robolectric): the sources are scanned
 * as text by [KotlinSourceScanner], whose lexer is pinned by its own tests
 * further down this file. The rules:
 *
 *  - Rule 1 — inside every `Log.[vdiwe](..)` call, no interpolated
 *    expression may name an address/mac, a `.systolic`/`.diastolic`/
 *    `.pulse` field, or a bare reading collection.
 *  - Rule 2 — NO string template anywhere in main sources may interpolate
 *    an address outside [addressAllowlist]. This is what keeps addresses
 *    out of exception messages and any future reason/detail text that may
 *    end up logged.
 *  - Rule 3 — no `XxxException(`/`XxxError(` message template may
 *    interpolate an address or a blood-pressure field.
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

    /** `.systolic` / `.diastolic` / `.pulse` as property accesses (`\b` keeps `.pulselessCount` out). */
    private val measurementField = Regex("\\.(systolic|diastolic|pulse)\\b")

    /**
     * A bare collection of readings (`confirmedRecords`, `.readings`, `.records`,
     * `.measurements`) NOT immediately followed by `.size` or `.count()` — i.e. the
     * collection itself would be printed, not its count.
     */
    private val bareReadingCollection =
        Regex("(?i)(?:\\b|\\.)(confirmedRecords|readings|records|measurements)\\b(?!\\.(size|count\\(\\)))")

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
        val violations = mainSources().flatMap { (path, file, text) ->
            KotlinSourceScanner.analyze(path, text).logCalls.flatMap { call ->
                call.interpolations.mapNotNull { interpolation ->
                    val reason = when {
                        addressWord.containsMatchIn(interpolation.expression) ->
                            "an address/mac (${interpolation.expression})"
                        measurementField.containsMatchIn(interpolation.expression) ->
                            "a measurement value (${interpolation.expression})"
                        bareReadingCollection.containsMatchIn(interpolation.expression) ->
                            "a bare reading collection (${interpolation.expression}) - log its .size instead"
                        else -> null
                    }
                    reason?.let {
                        "$file:${interpolation.line}: Log call interpolates $it${callSnippet(call.span)}"
                    }
                }
            }
        }
        assertTrue(
            "Log statements must never print a device address or a measurement value (epic tefal2garmin-gar R1):\n" +
                violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ //
    //  Rule 2 — address in any string template                            //
    // ------------------------------------------------------------------ //

    @Test
    fun noStringTemplateMayInterpolateAnAddressOutsideTheAllowlist() {
        val violations = mainSources().flatMap { (path, file, text) ->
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

    @Test
    fun throwableMessagesMustNotInterpolateAnAddressOrMeasurementValue() {
        val violations = mainSources().flatMap { (path, file, text) ->
            KotlinSourceScanner.analyze(path, text).throwableCalls.flatMap { call ->
                call.interpolations.mapNotNull { interpolation ->
                    val reason = when {
                        addressWord.containsMatchIn(interpolation.expression) ->
                            "an address (${interpolation.expression})"
                        measurementField.containsMatchIn(interpolation.expression) ->
                            "a measurement value (${interpolation.expression})"
                        else -> null
                    }
                    reason?.let {
                        "$file:${interpolation.line}: throwable message interpolates $it${callSnippet(call.span)}"
                    }
                }
            }
        }
        assertTrue(
            "Exception/Error messages must never embed a device address or a measurement value - " +
                "they reach the logs verbatim:\n${violations.joinToString("\n")}",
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
            val source = mainSources().firstOrNull { it.path == path }
                ?: throw AssertionError("allowlisted file not found under src/main/java: $path")
            KotlinSourceScanner.analyze(path, source.text).interpolations
                .none { addressWord.containsMatchIn(it.expression) }
        }
        assertTrue(
            "Stale address-allowlist entries (no address template left in them) - remove them: $stale",
            stale.isEmpty()
        )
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
    fun scannerDoesNotMistakeOtherCallsForLogCalls() {
        val src = kt("""logger.log(TAG, "not a Log call §address")""")
        val analysis = KotlinSourceScanner.analyze("t.kt", src)
        assertTrue(analysis.logCalls.isEmpty())
    }

    @Test
    fun ruleRegexesRespectWordBoundaries() {
        // `dialog` must not read as `dia`, `.pulselessCount` must not read as `.pulse`,
        // and a collection followed by .size is a count, not a leak.
        assertTrue(!addressWord.containsMatchIn("dialogTitle"))
        assertTrue(!addressWord.containsMatchIn("machine"))
        assertTrue(!measurementField.containsMatchIn("result.pulselessCount"))
        assertTrue(!bareReadingCollection.containsMatchIn("result.records.size"))
        assertTrue(!bareReadingCollection.containsMatchIn("newRecords"))
        // ...while the real leaks still trip:
        assertTrue(addressWord.containsMatchIn("device.address"))
        assertTrue(measurementField.containsMatchIn("it.systolic"))
        assertTrue(bareReadingCollection.containsMatchIn("outcome.records"))
        assertTrue(bareReadingCollection.containsMatchIn("confirmedRecords"))
    }

    // ------------------------------------------------------------------ //
    //  Source loading                                                     //
    // ------------------------------------------------------------------ //

    private data class MainSource(val path: String, val file: File, val text: String)

    /**
     * Unit tests run with the module directory as working directory. Fail
     * loudly (never silently green) when the sources are not where they are
     * expected, or when the scan finds suspiciously few Log calls.
     *
     * Scans every build-variant source set that exists - R1 holds for debug
     * and release alike - with `src/main/java` mandatory and the variant
     * sets (src/debug/java today) picked up when present.
     */
    private fun mainSources(): List<MainSource> {
        val moduleDir = File(System.getProperty("user.dir"))
        val mainRoot = File(moduleDir, "src/main/java")
        if (!mainRoot.isDirectory) {
            fail("main sources not found at $mainRoot - the test needs the app module as working directory")
        }
        val roots = listOfNotNull(
            mainRoot,
            File(moduleDir, "src/debug/java").takeIf { it.isDirectory },
        )
        val sources = roots.flatMap { root ->
            root.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".kt") }
                .sortedBy { it.path }
                .map { MainSource(it.relativeTo(root).invariantSeparatorsPath, it, it.readText()) }
        }
        val logCallCount = sources.sumOf { KotlinSourceScanner.analyze(it.path, it.text).logCalls.size }
        if (logCallCount < 100) {
            fail("only $logCallCount Log calls found in ${sources.size} files - the scanner is broken, not the sources")
        }
        return sources
    }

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
 */
internal object KotlinSourceScanner {

    data class CallSpan(val file: String, val line: Int, val args: String)

    data class Interpolation(val file: String, val line: Int, val expression: String)

    data class LogCall(val span: CallSpan, val interpolations: List<Interpolation>)

    data class ThrowableCall(val span: CallSpan, val interpolations: List<Interpolation>)

    data class Analysis(
        val logCalls: List<LogCall>,
        val throwableCalls: List<ThrowableCall>,
        val interpolations: List<Interpolation>,
    )

    private val logCallName = Regex("(?:^|\\.)Log\\.[vdiwe]$")

    private const val LOG = 0
    private const val THROWABLE = 1

    private class Span(val kind: Int, val start: Int, var depth: Int)

    private sealed class Ctx {
        object Code : Ctx()
        class Interp(var depth: Int, val exprStart: Int) : Ctx()
        class Str(val raw: Boolean) : Ctx()
    }

    private class Scanned(
        val interpolations: MutableList<Pair<Int, String>>,
        val logSpans: MutableList<IntRange>,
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
                    CallSpan(file, lineAt(starts, span.first), source.substring(span.first + 1, span.last)),
                    inSpan(span)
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
                        var end = i + 2
                        while (end < n && isIdentifierPart(source[end])) end++
                        scanned.interpolations.add(i to source.substring(i + 1, end))
                        consumed = end - i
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
                            (if (span.kind == LOG) scanned.logSpans else scanned.throwableSpans)
                                .add(span.start..i)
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
