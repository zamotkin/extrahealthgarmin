package com.zamotkin.extrahealthgarmin.data

import com.zamotkin.extrahealthgarmin.garmin.ApiGetResult
import com.zamotkin.extrahealthgarmin.garmin.BpUploadJournal
import com.zamotkin.extrahealthgarmin.garmin.GarminAuthError
import com.zamotkin.extrahealthgarmin.garmin.GarminConnectionError
import com.zamotkin.extrahealthgarmin.garmin.GarminNotFoundError
import com.zamotkin.extrahealthgarmin.garmin.GarminTokenStore
import com.zamotkin.extrahealthgarmin.garmin.GarminTokens
import com.zamotkin.extrahealthgarmin.garmin.GarminTooManyRequestsError
import com.zamotkin.extrahealthgarmin.garmin.GarminWeighInRecord
import com.zamotkin.extrahealthgarmin.garmin.JournalPersistence
import com.zamotkin.extrahealthgarmin.garmin.LoginResult
import com.zamotkin.extrahealthgarmin.garmin.MfaClientState
import com.zamotkin.extrahealthgarmin.garmin.TokenCrypto
import com.zamotkin.extrahealthgarmin.garmin.TokenPersistence
import com.zamotkin.extrahealthgarmin.garmin.UploadJournal
import com.zamotkin.extrahealthgarmin.garmin.UploadResult
import com.zamotkin.extrahealthgarmin.garmin.wellness.GarminWellnessPaths
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessReply
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessRemote
import com.zamotkin.extrahealthgarmin.omron.BloodPressureReading
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate

/**
 * [GarminRepository.wellnessGet] and its [GarminWellnessRemote] adapter — the
 * one door the reverse export (Garmin Connect -> Health Connect, task
 * tefal2garmin-reverse-export-l9k.4) uses to read Garmin. Same fixture style
 * as [GarminRepositoryBpTest]: the real repository over a counting fake
 * remote that THROWS unless a test staged a result (every zero-network claim
 * is proven), an in-memory token store and plain JUnit. Bug-named per the
 * TDD list; every value below is synthetic.
 */
class GarminWellnessRemoteTest {

    // ------------------------------------------------------------------ //
    //  Fakes (plain JUnit — no mocking frameworks)                        //
    // ------------------------------------------------------------------ //

    /**
     * Zero-config-throwing remote: [GarminRepository.wellnessGet] fails the
     * test unless it staged [result] or [exception]; the forward paths and
     * login/MFA/logout are not under test here and fail on touch. The
     * sign-out race hooks ([reached], [release]) hold a read in flight with
     * its tokens loaded, exactly when a signOut() lands. [rotatesTo] is a
     * pair the read runs on before it answers, reported through the
     * callback the way the real remote reports a refresh.
     */
    private class FakeRemote : GarminRemote {
        var result: ApiGetResult? = null
        var exception: Exception? = null
        var reached: CompletableDeferred<Unit>? = null
        var release: CompletableDeferred<Unit>? = null
        var rotatesTo: GarminTokens? = null

        var calls = 0
            private set
        var lastPath: String? = null
            private set
        var lastTokens: GarminTokens? = null
            private set

        override suspend fun wellnessGet(
            path: String,
            tokens: GarminTokens,
            onTokensRotated: (GarminTokens) -> Unit
        ): ApiGetResult {
            calls++
            lastPath = path
            lastTokens = tokens
            reached?.complete(Unit)
            release?.await()
            rotatesTo?.let(onTokensRotated)
            exception?.let { throw it }
            return result
                ?: throw AssertionError("wellnessGet must not be called without a staged result")
        }

        override suspend fun login(email: String, password: String): LoginResult =
            throw AssertionError("login() is not under test in GarminWellnessRemoteTest")

        override suspend fun resumeLogin(clientState: MfaClientState, code: String): GarminTokens =
            throw AssertionError("resumeLogin() is not under test in GarminWellnessRemoteTest")

        override suspend fun uploadWeighIns(records: List<GarminWeighInRecord>, tokens: GarminTokens): UploadResult =
            throw AssertionError("uploadWeighIns() is not under test in GarminWellnessRemoteTest")

        override suspend fun fetchExistingWeighIns(from: LocalDate, to: LocalDate, tokens: GarminTokens): ExistingWeighIns =
            throw AssertionError("fetchExistingWeighIns() is not under test in GarminWellnessRemoteTest")

        override suspend fun fetchProfileHeightMeters(tokens: GarminTokens): ProfileHeight =
            throw AssertionError("fetchProfileHeightMeters() is not under test in GarminWellnessRemoteTest")

        override suspend fun uploadBloodPressure(records: List<BloodPressureReading>, tokens: GarminTokens): UploadResult =
            throw AssertionError("uploadBloodPressure() is not under test in GarminWellnessRemoteTest")

        override fun logout() =
            throw AssertionError("logout() is not under test in GarminWellnessRemoteTest")
    }

    private class PlainTextCrypto : TokenCrypto {
        override fun encrypt(plaintext: String): String = plaintext
        override fun decrypt(stored: String): String = stored
    }

    private class InMemoryTokenPersistence : TokenPersistence {
        var stored: String? = null
        var removeCount = 0
        var writeCount = 0

        override fun read(): String? = stored

        override fun write(value: String) {
            stored = value
            writeCount++
        }

        override fun remove() {
            stored = null
            removeCount++
        }
    }

    private class InMemoryJournalPersistence : JournalPersistence {
        var stored: String? = null
        override fun load(): String? = stored
        override fun save(json: String) {
            stored = json
        }
    }

    private val remote = FakeRemote()
    private val tokenPersistence = InMemoryTokenPersistence()
    private val tokenStore = GarminTokenStore(tokenPersistence, PlainTextCrypto())
    private val repository = GarminRepository(
        remote,
        tokenStore,
        UploadJournal(InMemoryJournalPersistence()), // the forward path is not under test
        bpJournal = BpUploadJournal(InMemoryJournalPersistence())
    )

    // ------------------------------------------------------------------ //
    //  The happy path and the sign-out gate                               //
    // ------------------------------------------------------------------ //

    /** Catches rotated tokens being dropped after a read (they would force a re-login once the old refresh token expires). */
    @Test
    fun `rotated_tokens_are_saved_through_the_gate`() = runTest {
        tokenStore.save(TOKENS)
        val writesBefore = tokenPersistence.writeCount
        val rotated = GarminTokens("jwt-new", "rt-new", TOKENS.diClientId)
        remote.result = ApiGetResult(body = "[]", tokens = rotated)

        val reply = repository.wellnessGet(PATH)

        assertTrue("expected Ok, was $reply", reply is WellnessReply.Ok)
        assertEquals("[]", (reply as WellnessReply.Ok).body)
        assertEquals("the rotated tokens must replace the stored ones", rotated, tokenStore.load())
        assertEquals("exactly one token save: the rotated pair, through the gate", writesBefore + 1, tokenPersistence.writeCount)
        assertEquals(1, remote.calls)
        assertEquals("the path reaches the remote as given", PATH, remote.lastPath)
        assertEquals("the stored tokens drive the read", TOKENS, remote.lastTokens)
    }

    /**
     * Catches a read that did not rotate the tokens saving the stored pair
     * once more: one Keystore encryption and a preferences write per read,
     * for nothing - the export makes up to sixty per pass. The final pair
     * of a read is saved only when it differs from the pair the read loaded
     * and was not already reported (one save per pair).
     */
    @Test
    fun `an_unrotated_read_saves_nothing`() = runTest {
        tokenStore.save(TOKENS)
        val writesBefore = tokenPersistence.writeCount
        remote.result = ApiGetResult(body = "[]", tokens = TOKENS)

        val reply = repository.wellnessGet(PATH)

        assertTrue("expected Ok, was $reply", reply is WellnessReply.Ok)
        assertEquals("[]", (reply as WellnessReply.Ok).body)
        assertEquals("the stored pair stays as it was", TOKENS, tokenStore.load())
        assertEquals("an unrotated read saves nothing", writesBefore, tokenPersistence.writeCount)
        assertEquals(1, remote.calls)
    }

    /**
     * Catches the session coming back after a sign-out (the xlg.7 review
     * race): a read that loaded its tokens before [GarminRepository.signOut]
     * finishes with rotated tokens, and saving them would resurrect the
     * session the sign-out just cleared. The gate must hold here too - the
     * same [GarminRepository.persistRotatedTokens] the upload paths use.
     */
    @Test
    fun `tokens_rotated_during_a_pass_are_not_saved_after_sign_out`() = runTest {
        tokenStore.save(TOKENS)
        val writesBefore = tokenPersistence.writeCount
        val rotated = GarminTokens("jwt-late", "rt-late", TOKENS.diClientId)
        remote.result = ApiGetResult(body = "{}", tokens = rotated)
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        remote.reached = reached
        remote.release = release

        var reply: WellnessReply? = null
        val read = launch { reply = repository.wellnessGet(PATH) }
        reached.await() // the read is in flight, its tokens loaded
        repository.signOut()
        assertFalse("sign-out clears the stored session", repository.hasStoredToken())

        release.complete(Unit) // the read finishes with rotated tokens
        read.join()

        assertTrue("the read itself still answers, was $reply", reply is WellnessReply.Ok)
        assertEquals("{}", (reply as WellnessReply.Ok).body)
        assertNull("the late token save must not resurrect the session", tokenStore.load())
        assertFalse(repository.hasStoredToken())
        assertEquals("no write may reach the token persistence after the sign-out", writesBefore, tokenPersistence.writeCount)
    }

    // ------------------------------------------------------------------ //
    //  Rotated tokens on a read that fails                                //
    // ------------------------------------------------------------------ //

    /**
     * Catches the rotated pair being dropped when the read then answers 404
     * (RS-4 review): the pair is only REPORTED while the call runs - the
     * result that would carry it is never returned - so it must be saved the
     * moment the remote reports it. A 404 is the export's routine "no data".
     */
    @Test
    fun `rotated_tokens_are_kept_when_the_read_answers_404`() = runTest {
        tokenStore.save(TOKENS)
        val writesBefore = tokenPersistence.writeCount
        val rotated = GarminTokens("jwt-rotated", "rt-rotated", TOKENS.diClientId)
        remote.rotatesTo = rotated
        remote.exception = GarminNotFoundError("API $PATH returned HTTP 404")

        val reply = repository.wellnessGet(PATH)

        assertEquals(WellnessReply.NoData, reply)
        assertEquals("the pair the read ran on must replace the stored ones", rotated, tokenStore.load())
        assertEquals("exactly one token save: the reported pair, through the gate", writesBefore + 1, tokenPersistence.writeCount)
        assertEquals("a 404 is not an auth problem - nothing is removed", 0, tokenPersistence.removeCount)
    }

    /** The same for a rate limit: the pair is kept and the reply stays RateLimited. */
    @Test
    fun `rotated_tokens_are_kept_when_the_read_is_rate_limited`() = runTest {
        tokenStore.save(TOKENS)
        val writesBefore = tokenPersistence.writeCount
        val rotated = GarminTokens("jwt-rotated", "rt-rotated", TOKENS.diClientId)
        remote.rotatesTo = rotated
        remote.exception = GarminTooManyRequestsError("API $PATH returned HTTP 429 - rate limited")

        val reply = repository.wellnessGet(PATH)

        assertEquals(WellnessReply.RateLimited, reply)
        assertEquals("the pair the read ran on must replace the stored ones", rotated, tokenStore.load())
        assertEquals("exactly one token save: the reported pair, through the gate", writesBefore + 1, tokenPersistence.writeCount)
        assertEquals("a rate limit is not an auth problem - nothing is removed", 0, tokenPersistence.removeCount)
    }

    /**
     * The sign-out twin of the 404 case - the same read, only the sign-out
     * added: a pair reported while the read is in flight goes through the
     * same gate, so a sign-out that lands before the report keeps it from
     * resurrecting the session.
     */
    @Test
    fun `a_rotation_reported_during_a_pass_in_flight_at_sign_out_is_not_saved`() = runTest {
        tokenStore.save(TOKENS)
        val writesBefore = tokenPersistence.writeCount
        remote.rotatesTo = GarminTokens("jwt-late", "rt-late", TOKENS.diClientId)
        remote.exception = GarminNotFoundError("API $PATH returned HTTP 404")
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        remote.reached = reached
        remote.release = release

        var reply: WellnessReply? = null
        val read = launch { reply = repository.wellnessGet(PATH) }
        reached.await() // the read is in flight, its tokens loaded
        repository.signOut()
        assertFalse("sign-out clears the stored session", repository.hasStoredToken())

        release.complete(Unit) // the read reports its rotated pair, then answers 404
        read.join()

        assertEquals(WellnessReply.NoData, reply)
        assertNull("the reported pair must not resurrect the session", tokenStore.load())
        assertFalse(repository.hasStoredToken())
        assertEquals("no write may reach the token persistence after the sign-out", writesBefore, tokenPersistence.writeCount)
    }

    // ------------------------------------------------------------------ //
    //  Reply mapping                                                      //
    // ------------------------------------------------------------------ //

    /** Catches a 404 surfacing as an error: a range or a night Garmin has nothing for is not a failure. */
    @Test
    fun `not_found_is_no_data`() = runTest {
        tokenStore.save(TOKENS)
        remote.exception = GarminNotFoundError("API $PATH returned HTTP 404")

        val reply = repository.wellnessGet(PATH)

        assertEquals(WellnessReply.NoData, reply)
        assertEquals("a 404 is not an auth problem - tokens must survive", TOKENS, tokenStore.load())
        assertEquals(0, tokenPersistence.removeCount)
    }

    /** Catches a rejected session leaving dead tokens behind, exactly like the weigh-in upload path. */
    @Test
    fun `auth_error_clears_tokens_and_reports_login_required`() = runTest {
        tokenStore.save(TOKENS)
        remote.exception = GarminAuthError("API $PATH: token rejected (HTTP 401) even after refresh")

        val reply = repository.wellnessGet(PATH)

        assertEquals(WellnessReply.LoginRequired, reply)
        assertNull("dead tokens must be cleared", tokenStore.load())
        assertEquals("token persistence must be emptied", 1, tokenPersistence.removeCount)
        assertFalse(repository.hasStoredToken())
    }

    /** Catches a rate limit being read as a session or transport problem. */
    @Test
    fun `too_many_requests_is_rate_limited`() = runTest {
        tokenStore.save(TOKENS)
        remote.exception = GarminTooManyRequestsError("API $PATH returned HTTP 429 - rate limited")

        val reply = repository.wellnessGet(PATH)

        assertEquals(WellnessReply.RateLimited, reply)
        assertEquals("a rate limit is not an auth problem - tokens must survive", TOKENS, tokenStore.load())
        assertEquals(0, tokenPersistence.removeCount)
    }

    /** Catches the status being lost (the engine's reason would be blind) or a response body leaking into it. */
    @Test
    fun `connection_error_is_unavailable_with_the_status`() = runTest {
        tokenStore.save(TOKENS)
        remote.exception = GarminConnectionError("API $PATH failed: HTTP 500 after 3 attempt(s)")

        val reply = repository.wellnessGet(PATH)

        assertEquals("GarminConnectionError HTTP 500", unavailableReason(reply))
        assertEquals("a server failure is not an auth problem - tokens must survive", TOKENS, tokenStore.load())
    }

    /** Catches the detail quoting the exception's message: a network failure's message names the path, and must not reach a log as a reason. */
    @Test
    fun `a_connection_error_without_a_status_is_unavailable_by_class_name`() = runTest {
        tokenStore.save(TOKENS)
        remote.exception = GarminConnectionError("Network failure during GET $PATH: timeout")

        assertEquals("GarminConnectionError", unavailableReason(repository.wellnessGet(PATH)))
    }

    /** Catches an unexpected exception crashing the export or leaking its message into the reply. */
    @Test
    fun `an_unexpected_exception_is_unavailable_by_class_name`() = runTest {
        tokenStore.save(TOKENS)
        remote.exception = IllegalStateException("parser blew up on {\"lastNightAvg\": 42}")

        assertEquals("IllegalStateException", unavailableReason(repository.wellnessGet(PATH)))
        assertEquals("an unexpected failure is not an auth problem - tokens must survive", TOKENS, tokenStore.load())
    }

    // ------------------------------------------------------------------ //
    //  Preconditions and cancellation                                    //
    // ------------------------------------------------------------------ //

    /** Catches a request going out on a session that is already gone. */
    @Test
    fun `no_stored_token_is_login_required_without_a_request`() = runTest {
        val reply = repository.wellnessGet(PATH)

        assertEquals(WellnessReply.LoginRequired, reply)
        assertEquals("no read may happen without tokens", 0, remote.calls)
        assertEquals(0, tokenPersistence.removeCount)
    }

    /** Catches a cancellation folded into an Unavailable reply (ADR-09: cancellation always propagates). */
    @Test
    fun `cancellation_is_rethrown`() = runTest {
        tokenStore.save(TOKENS)
        remote.exception = CancellationException("pass cancelled")

        try {
            repository.wellnessGet(PATH)
            fail("a cancellation must be rethrown, never mapped")
        } catch (e: CancellationException) {
            // expected
        }
        assertEquals("a cancellation touches neither the tokens nor the journal", TOKENS, tokenStore.load())
    }

    // ------------------------------------------------------------------ //
    //  The adapter                                                        //
    // ------------------------------------------------------------------ //

    /** Catches the adapter answering on its own instead of through the repository's gate. */
    @Test
    fun `garmin_wellness_remote_delegates_to_the_repository`() = runTest {
        tokenStore.save(TOKENS)
        remote.result = ApiGetResult(body = "{\"hrvSummaries\":[]}", tokens = TOKENS)
        val wellnessRemote = GarminWellnessRemote(repository)

        val reply = wellnessRemote.get(PATH)

        assertEquals("{\"hrvSummaries\":[]}", okBody(reply))
        assertEquals(1, remote.calls)
        assertEquals(PATH, remote.lastPath)
        assertTrue("the adapter must speak the wellness contract", wellnessRemote is WellnessRemote)

        // The repository's preconditions hold through the adapter too.
        repository.signOut()
        assertEquals(WellnessReply.LoginRequired, wellnessRemote.get(PATH))
        assertEquals("no second request on a signed-out session", 1, remote.calls)
    }

    /** The body of an [WellnessReply.Ok] (a plain class: identity equality), null for any other reply. */
    private fun okBody(reply: WellnessReply): String? = (reply as? WellnessReply.Ok)?.body

    /** The reason of an [WellnessReply.Unavailable] (a plain class: identity equality), null for any other reply. */
    private fun unavailableReason(reply: WellnessReply): String? = (reply as? WellnessReply.Unavailable)?.reason

    companion object {
        private val TOKENS = GarminTokens(
            diToken = "jwt-access",
            diRefreshToken = "jwt-refresh",
            diClientId = "GARMIN_CONNECT_MOBILE_ANDROID_DI_2025Q2"
        )

        /** A real wellness path, so the adapter is proven to forward it unchanged. */
        private val PATH: String = GarminWellnessPaths.hrvRange(LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-10"))
    }
}
