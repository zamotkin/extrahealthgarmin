package com.zamotkin.extrahealthgarmin.data

import android.content.Context
import android.util.Log
import com.zamotkin.extrahealthgarmin.garmin.ApiGetResult
import com.zamotkin.extrahealthgarmin.garmin.BpUploadJournal
import com.zamotkin.extrahealthgarmin.garmin.GarminAuthClient
import com.zamotkin.extrahealthgarmin.garmin.GarminAuthError
import com.zamotkin.extrahealthgarmin.garmin.GarminConnectionError
import com.zamotkin.extrahealthgarmin.garmin.GarminExistingWeighIn
import com.zamotkin.extrahealthgarmin.garmin.GarminExistingWeighIns
import com.zamotkin.extrahealthgarmin.garmin.GarminNotFoundError
import com.zamotkin.extrahealthgarmin.garmin.GarminProfileHeight
import com.zamotkin.extrahealthgarmin.garmin.GarminTooManyRequestsError
import com.zamotkin.extrahealthgarmin.garmin.GarminTokenStore
import com.zamotkin.extrahealthgarmin.garmin.GarminTokens
import com.zamotkin.extrahealthgarmin.garmin.GarminUploadClient
import com.zamotkin.extrahealthgarmin.garmin.GarminValidationError
import com.zamotkin.extrahealthgarmin.garmin.GarminWeighInRecord
import com.zamotkin.extrahealthgarmin.garmin.KeystoreAesCrypto
import com.zamotkin.extrahealthgarmin.garmin.LoginResult
import com.zamotkin.extrahealthgarmin.garmin.MfaClientState
import com.zamotkin.extrahealthgarmin.garmin.SharedPreferencesTokenPersistence
import com.zamotkin.extrahealthgarmin.garmin.UploadJournal
import com.zamotkin.extrahealthgarmin.garmin.UploadResult
import com.zamotkin.extrahealthgarmin.garmin.bpJournalKey
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessReply
import com.zamotkin.extrahealthgarmin.omron.BloodPressureReading
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/**
 * Status of a Garmin login attempt, for the UI layer. [Failed.reason] is a
 * human-readable message (English; the UI decides on presentation).
 */
sealed class LoginStatus {
    object Success : LoginStatus()
    object NeedsMfa : LoginStatus()
    data class Failed(val reason: String) : LoginStatus()
}

/**
 * The UI-facing contract for the Garmin API import feature. Implementations
 * never throw: every failure maps onto [LoginStatus.Failed] or an
 * [UploadOutcome] variant.
 */
interface GarminUploadOrchestrator {
    suspend fun login(email: String, password: String, mfaCode: String? = null): LoginStatus

    /**
     * Records-based upload: deduplicates [records] against the journal and
     * against the weigh-ins Garmin Connect already holds, uploads the rest as
     * one batch and reports an [UploadOutcome]. No
     * residual file is produced — unconfirmed records simply stay
     * un-journaled and are retried by the next call. Never throws.
     */
    suspend fun uploadNewRecords(records: List<GarminWeighInRecord>): UploadOutcome

    fun hasStoredToken(): Boolean

    /**
     * Clears the stored Garmin tokens (user sign-out, task
     * tefal2garmin-app-redesign-v3-xlg.7). Nothing else: the dedup journals
     * and the sync state stay intact, so a later [login] resumes exactly
     * where the sync left off — the same invariant as the automatic token
     * clear on an auth failure.
     */
    fun signOut()
}

/**
 * Network seam over the task-1/2 clients so [GarminRepository] can be tested
 * with plain fakes (the real clients are final classes doing live HTTP).
 */
internal interface GarminRemote {
    suspend fun login(email: String, password: String): LoginResult

    suspend fun resumeLogin(clientState: MfaClientState, code: String): GarminTokens

    suspend fun uploadWeighIns(
        records: List<GarminWeighInRecord>,
        tokens: GarminTokens
    ): UploadResult

    /** Weigh-ins Garmin Connect already holds for [from]..[to] (local dates, inclusive). */
    suspend fun fetchExistingWeighIns(
        from: LocalDate,
        to: LocalDate,
        tokens: GarminTokens
    ): ExistingWeighIns

    /** Height (metres) from the Garmin user profile, null when unset. */
    suspend fun fetchProfileHeightMeters(tokens: GarminTokens): ProfileHeight
    suspend fun uploadBloodPressure(
        records: List<BloodPressureReading>,
        tokens: GarminTokens
    ): UploadResult

    /**
     * Discards any pending MFA flow on the underlying auth client, exactly
     * like [com.zamotkin.extrahealthgarmin.garmin.GarminAuthClient.logout]. Needed
     * before a fresh [login] can restart an MFA flow (the "resend code" path).
     */
    fun logout()

    /**
     * One authenticated GET on the stored session ([tokens]), returning the
     * body plus the possibly refreshed tokens. The reverse export's only
     * Garmin read (task tefal2garmin-reverse-export-l9k.4); the default body
     * keeps every test fake of this seam untouched.
     *
     * [onTokensRotated] is invoked with every rotated pair the read runs on
     * before the request that uses it (see
     * [com.zamotkin.extrahealthgarmin.garmin.GarminAuthClient.apiGet]), so
     * a caller persisting the session keeps the pair even when the read then
     * throws; its default keeps the callers that read only the result
     * untouched.
     */
    suspend fun wellnessGet(
        path: String,
        tokens: GarminTokens,
        onTokensRotated: (GarminTokens) -> Unit = {}
    ): ApiGetResult =
        throw UnsupportedOperationException("wellness reads are not available on this remote")
}

/** [GarminRemote.fetchExistingWeighIns] result plus the (possibly refreshed) tokens it used. */
internal data class ExistingWeighIns(
    val weighIns: List<GarminExistingWeighIn>,
    val tokens: GarminTokens
)

/** [GarminRemote.fetchProfileHeightMeters] result plus the (possibly refreshed) tokens it used. */
internal data class ProfileHeight(
    val heightMeters: Double?,
    val tokens: GarminTokens
)

/** Production [GarminRemote]: the real HTTP clients over one shared auth session. */
internal class HttpGarminRemote(
    private val authClient: GarminAuthClient,
    private val uploadClient: GarminUploadClient
) : GarminRemote {

    override suspend fun login(email: String, password: String): LoginResult =
        authClient.login(email, password)

    override suspend fun resumeLogin(clientState: MfaClientState, code: String): GarminTokens =
        authClient.resumeLogin(clientState, code)

    override suspend fun uploadWeighIns(
        records: List<GarminWeighInRecord>,
        tokens: GarminTokens
    ): UploadResult = uploadClient.uploadWeighIns(records, tokens)

    override suspend fun fetchExistingWeighIns(
        from: LocalDate,
        to: LocalDate,
        tokens: GarminTokens
    ): ExistingWeighIns {
        val result = authClient.apiGet(tokens, GarminExistingWeighIns.rangePath(from, to))
        return ExistingWeighIns(GarminExistingWeighIns.parse(result.body), result.tokens)
    }

    override suspend fun fetchProfileHeightMeters(tokens: GarminTokens): ProfileHeight {
        val result = authClient.apiGet(tokens, GarminProfileHeight.PATH)
        return ProfileHeight(GarminProfileHeight.parseMeters(result.body), result.tokens)
    }
    override suspend fun uploadBloodPressure(
        records: List<BloodPressureReading>,
        tokens: GarminTokens
    ): UploadResult = uploadClient.uploadBloodPressure(records, tokens)

    /**
     * The same authenticated GET the existing-weigh-ins and profile reads
     * use: refresh-on-expiry, one retry after a 401 - and every rotated pair
     * reported through [onTokensRotated] before the request that uses it.
     */
    override suspend fun wellnessGet(
        path: String,
        tokens: GarminTokens,
        onTokensRotated: (GarminTokens) -> Unit
    ): ApiGetResult =
        authClient.apiGet(tokens, path, onTokensRotated)

    override fun logout() = authClient.logout()
}

/**
 * Data-layer orchestration behind [GarminUploadOrchestrator]: deduplicates
 * weigh-in records against the local [UploadJournal] and against Garmin
 * Connect's own weigh-in list ([GarminExistingWeighIns]), and blood-pressure
 * readings against [BpUploadJournal] (see [uploadBloodPressure]); drives
 * login/MFA-resume/upload through the task-1/2 clients, and reports every
 * failure as a typed outcome.
 *
 * Never throws across the interface: exceptions become [LoginStatus.Failed]
 * or [UploadOutcome] variants. Retry/backoff is owned by the clients — this
 * class makes at most one upload attempt per call.
 */
class GarminRepository internal constructor(
    private val remote: GarminRemote,
    private val tokenStore: GarminTokenStore,
    private val journal: UploadJournal,
    /** Zone that maps a weigh-in onto Garmin's local `calendarDate`. */
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val bpJournal: BpUploadJournal
) : GarminUploadOrchestrator {

    constructor(context: Context) : this(
        remote = defaultRemote(),
        tokenStore = GarminTokenStore(
            SharedPreferencesTokenPersistence(context),
            KeystoreAesCrypto()
        ),
        journal = UploadJournal.inFilesDir(context.filesDir),
        bpJournal = BpUploadJournal.inFilesDir(context.filesDir)
    )

    /**
     * Client state of the MFA flow returned by the last [login] that answered
     * NeedsMfa, or null. Remembered here because the real client keeps the
     * flow alive in its own `pendingMfa` (a second `login` throws) — the
     * resume must reuse THIS state, and a resend must `logout()` first.
     */
    @Volatile
    private var pendingMfaClientState: MfaClientState? = null

    /**
     * Single-flight guard for [uploadBloodPressure] (task tefal2garmin-n3q):
     * held across the whole filterNew -> upload -> markUploaded sequence so
     * concurrent invocations serialize instead of racing the check-then-act
     * dedup — without it, two passes can both pass filterNew before either
     * marks the journal and the same reading uploads to Garmin twice.
     */
    private val bpUploadMutex = Mutex()

    /**
     * Sign-out gate (task xlg.8, the xlg.7 review): an upload pass that
     * loaded its tokens BEFORE [signOut] may still finish and try to persist
     * its (possibly rotated) tokens — which would resurrect the session the
     * sign-out just cleared (hasStoredToken() true again on the next start,
     * the worker happily syncing on). While set, upload paths drop their
     * token saves; the next successful [login] clears it.
     */
    @Volatile
    private var signedOut: Boolean = false

    // ------------------------------------------------------------------ //
    //  GarminUploadOrchestrator                                           //
    // ------------------------------------------------------------------ //

    override fun hasStoredToken(): Boolean = tokenStore.load() != null

    override fun signOut() {
        // Only the tokens go; the journals and the sync state are not this
        // repository's to touch. A half-finished MFA flow is dropped too, so
        // the next sign-in starts a fresh login instead of resuming a dead one.
        pendingMfaClientState = null
        signedOut = true
        tokenStore.clear()
    }

    override suspend fun login(email: String, password: String, mfaCode: String?): LoginStatus =
        withContext(Dispatchers.IO) {
            try {
                val pending = pendingMfaClientState
                when {
                    // Code entry after MFA_REQUIRED: resume the STORED flow —
                    // calling login() again is deadlocked by the auth client's
                    // pendingMfa gate ("MFA login already in progress").
                    mfaCode != null && pending != null -> {
                        val tokens = remote.resumeLogin(pending, mfaCode)
                        pendingMfaClientState = null
                        loginSucceeded(tokens)
                        LoginStatus.Success
                    }
                    // Resend code with a pending flow: the client gate must be
                    // cleared first, then a fresh login restarts the MFA flow.
                    pending != null -> {
                        remote.logout()
                        pendingMfaClientState = null
                        freshLogin(email, password, mfaCode)
                    }
                    else -> freshLogin(email, password, mfaCode)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Login failed: ${reasonOf(e)}")
                LoginStatus.Failed(reasonOf(e))
            }
        }

    /**
     * Plain login attempt (no pending MFA flow). A NeedsMfa answer stores the
     * client state so a later code entry can resume this exact flow; a failed
     * resume keeps it, so the user may retry with a corrected code.
     */
    private suspend fun freshLogin(email: String, password: String, mfaCode: String?): LoginStatus {
        return when (val result = remote.login(email, password)) {
            is LoginResult.NeedsMfa -> {
                pendingMfaClientState = result.clientState
                if (mfaCode == null) {
                    LoginStatus.NeedsMfa
                } else {
                    // A code was supplied together with the credentials: resume
                    // the flow this very login just started.
                    val tokens = remote.resumeLogin(result.clientState, mfaCode)
                    pendingMfaClientState = null
                    loginSucceeded(tokens)
                    LoginStatus.Success
                }
            }
            is LoginResult.Success -> {
                pendingMfaClientState = null
                loginSucceeded(result.tokens)
                LoginStatus.Success
            }
        }
    }

    /**
     * Persists the tokens a successful login produced. A fresh login ends
     * any sign-out (its tokens ARE the new session), so this also clears the
     * [signedOut] gate — only the saves of in-flight upload passes stay
     * suppressed.
     */
    private fun loginSucceeded(tokens: GarminTokens) {
        signedOut = false
        tokenStore.save(tokens)
    }

    /**
     * Persists the (possibly rotated) tokens an upload pass actually used —
     * unless the user signed out while the pass was in flight: a pass that
     * loaded its tokens before [signOut] must not write them back, or the
     * session the sign-out cleared resurrects itself (the xlg.7 review
     * race). The pass's own outcome (upload, journaling) is untouched —
     * only the persistence of tokens is gated.
     *
     * `internal` since the security review of 3.5.0: the blood-pressure and
     * hydration gateways (`GarminBloodPressureRepository`,
     * `GarminHydrationRepository` through their `persistTokens` parameter,
     * handed in by `RealHealthSyncFacade`) save their rotated tokens through
     * this same gate of the shared repository - they used to write through
     * their own token store, which let a pass running during a sign-out
     * restore the session. Every token save of a pass that runs on the
     * stored session belongs here.
     */
    internal fun persistRotatedTokens(tokens: GarminTokens) {
        if (signedOut) {
            Log.d(TAG, "Upload: dropping the token save - the user signed out during the pass")
            return
        }
        tokenStore.save(tokens)
    }

    override suspend fun uploadNewRecords(records: List<GarminWeighInRecord>): UploadOutcome =
        withContext(Dispatchers.IO) {
            val newRecords = journal.filterNew(records)
            if (newRecords.isEmpty()) {
                Log.d(TAG, "Upload: journal covers every record - skipping network")
                return@withContext UploadOutcome.NotNeeded
            }

            val tokens = tokenStore.load()
            if (tokens == null) {
                Log.d(TAG, "Upload: no stored DI tokens - login required")
                return@withContext UploadOutcome.LoginRequired
            }

            // Range validation BEFORE any network call: the FIT uint16 field
            // scales would silently truncate out-of-range floats.
            try {
                GarminWeighInRecord.validateRanges(newRecords)
            } catch (e: GarminValidationError) {
                return@withContext UploadOutcome.Retryable(
                    e.message ?: "Value outside plausible range"
                )
            }

            try {
                // Server-side dedup BEFORE uploading: weigh-ins that reached
                // Garmin some other way are journaled, not re-sent. A failed
                // lookup uploads nothing (mapped below like an upload failure)
                // - never risk a duplicate.
                val days = newRecords.map { GarminExistingWeighIns.localDate(it, zone()) }
                val existing = remote.fetchExistingWeighIns(
                    days.min().minusDays(1), days.max().plusDays(1), tokens
                )
                val (alreadyInGarmin, toUpload) = newRecords.partition {
                    GarminExistingWeighIns.isAlreadyPresent(it, existing.weighIns, zone())
                }
                if (alreadyInGarmin.isNotEmpty()) {
                    Log.d(TAG, "Upload: ${alreadyInGarmin.size} record(s) already in Garmin Connect - journaled, not re-sent")
                    journal.markSent(alreadyInGarmin.map { it.journalKey() })
                }
                if (toUpload.isEmpty()) {
                    persistRotatedTokens(existing.tokens)
                    return@withContext UploadOutcome.NotNeeded
                }
                val (uploadBatch, uploadTokens) = withProfileBmi(toUpload, existing.tokens)
                when (val result = remote.uploadWeighIns(uploadBatch, uploadTokens)) {
                    is UploadResult.Success -> {
                        journal.markSent(toUpload.map { it.journalKey() })
                        // Persist the (possibly rotated) tokens the upload actually
                        // used — dropping them forces a re-login once the old
                        // refresh token expires (task 5 fix).
                        persistRotatedTokens(result.tokens)
                        Log.d(TAG, "Upload: ${toUpload.size} records confirmed by Garmin")
                        UploadOutcome.Success(toUpload.size)
                    }
                    is UploadResult.Partial -> {
                        // Journal ONLY the provably imported keys; everything
                        // else stays retriable.
                        journal.markSent(result.succeededKeys)
                        persistRotatedTokens(result.tokens)
                        val succeeded = result.succeededKeys.toHashSet()
                        UploadOutcome.Partial(
                            uploadedCount = toUpload.count { it.journalKey() in succeeded },
                            failureMessages = result.failureMessages
                        )
                    }
                }
            } catch (e: GarminAuthError) {
                Log.w(TAG, "Upload: auth rejected (${reasonOf(e)}) - clearing stored tokens")
                tokenStore.clear()
                UploadOutcome.LoginRequired
            } catch (e: GarminTooManyRequestsError) {
                UploadOutcome.Retryable(reasonOf(e))
            } catch (e: GarminConnectionError) {
                UploadOutcome.Retryable(reasonOf(e))
            } catch (e: GarminValidationError) {
                // Defensive: the client re-validates before encoding; nothing was sent.
                UploadOutcome.Retryable(reasonOf(e))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Unreachable by construction — kept so the interface can
                // never throw.
                Log.w(TAG, "Upload failed unexpectedly", e)
                UploadOutcome.Retryable("Unexpected error: ${reasonOf(e)}")
            }
        }

    /**
     * Fills a missing BMI from the Garmin profile height (Health Connect often
     * has no height record). Best effort: when the profile read fails or has
     * no height, the records go up without BMI, exactly as before. Auth errors
     * propagate so the caller clears the tokens as for any other request.
     */
    private suspend fun withProfileBmi(
        records: List<GarminWeighInRecord>,
        tokens: GarminTokens
    ): Pair<List<GarminWeighInRecord>, GarminTokens> {
        if (records.none { it.bmi == null }) return records to tokens
        val profile = try {
            remote.fetchProfileHeightMeters(tokens)
        } catch (e: GarminConnectionError) {
            Log.w(TAG, "Upload: profile height unavailable (${reasonOf(e)}) - uploading without BMI")
            return records to tokens
        } catch (e: GarminTooManyRequestsError) {
            Log.w(TAG, "Upload: profile height rate limited - uploading without BMI")
            return records to tokens
        }
        val height = profile.heightMeters ?: return records to profile.tokens
        // No height value in the log - it is a measurement (epic tefal2garmin-gar R1).
        Log.d(TAG, "Upload: BMI filled from the Garmin profile height")
        return records.map { GarminProfileHeight.withBmi(it, height) } to profile.tokens
    }

    /**
     * Blood-pressure counterpart of [uploadNewRecords] (epic tefal2garmin-939,
     * direct upload only — no export/share path anywhere). Deduplicates
     * [records] against the local [BpUploadJournal] (composite key =
     * timestampEpochSec + userSlot, so USER1 and USER2 never dedup each
     * other), uploads the new ones as ONE blood_pressure FIT batch through
     * the same client path and exception mapping as weigh-ins, and on a
     * confirmed import journals the confirmed records and returns them as
     * [UploadOutcome.BpUploaded.confirmedRecords] — repository-agnostic: this
     * class neither knows nor touches the caller's own sync bookkeeping (the
     * caller marks the confirmed records synced in its store). Never throws.
     *
     * Concurrency contract (task tefal2garmin-n3q): the whole
     * filterNew -> upload -> markUploaded sequence runs under a per-instance
     * single-flight mutex — a concurrent caller of THIS instance WAITS, then
     * sees the journal already updated and answers
     * [UploadOutcome.NotNeeded] with zero network, so a reading is never
     * uploaded twice. Cross-process or cross-instance concurrency (two
     * repositories over one journal file) is NOT serialized by this mutex;
     * it is defused at the persistence layer by [BpUploadJournal]'s
     * merge-on-save — which protects the journal FILE but not the upload
     * flow (a stale second instance still answers filterNew from its
     * in-memory cache). Same-process callers therefore share one repository
     * instance: since task tefal2garmin-szf every production construction
     * site goes through
     * [com.zamotkin.extrahealthgarmin.health.HealthSyncWiring]
     * .garminRepository, the process-wide memo — mirroring
     * [com.zamotkin.extrahealthgarmin.health.SyncEngine]'s same-process
     * serialization contract.
     */
    suspend fun uploadBloodPressure(records: List<BloodPressureReading>): UploadOutcome =
        withContext(Dispatchers.IO) {
            bpUploadMutex.withLock {
                val newRecords = bpJournal.filterNew(records)
                if (newRecords.isEmpty()) {
                    Log.d(TAG, "BP upload: journal covers every record - skipping network")
                    return@withContext UploadOutcome.NotNeeded
                }

                val tokens = tokenStore.load()
                if (tokens == null) {
                    Log.d(TAG, "BP upload: no stored DI tokens - login required")
                    return@withContext UploadOutcome.LoginRequired
                }

                try {
                    when (val result = remote.uploadBloodPressure(newRecords, tokens)) {
                        is UploadResult.Success -> {
                            bpJournal.markUploaded(newRecords)
                            // Persist the (possibly rotated) tokens the upload actually used.
                            persistRotatedTokens(result.tokens)
                            Log.d(TAG, "BP upload: ${newRecords.size} records confirmed by Garmin")
                            UploadOutcome.BpUploaded(newRecords)
                        }
                        is UploadResult.Partial -> {
                            // Journal ONLY the provably imported records; everything
                            // else stays retriable.
                            val confirmedByKey = result.succeededKeys.toHashSet()
                            val confirmed = newRecords.filter { it.bpJournalKey() in confirmedByKey }
                            bpJournal.markUploaded(confirmed)
                            persistRotatedTokens(result.tokens)
                            UploadOutcome.BpUploaded(confirmed, result.failureMessages)
                        }
                    }
                } catch (e: GarminAuthError) {
                    Log.w(TAG, "BP upload: auth rejected (${reasonOf(e)}) - clearing stored tokens")
                    tokenStore.clear()
                    UploadOutcome.LoginRequired
                } catch (e: GarminTooManyRequestsError) {
                    UploadOutcome.Retryable(reasonOf(e))
                } catch (e: GarminConnectionError) {
                    UploadOutcome.Retryable(reasonOf(e))
                } catch (e: GarminValidationError) {
                    // Defensive: the client validates before encoding; nothing was sent.
                    UploadOutcome.Retryable(reasonOf(e))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Unreachable by construction — kept so the method can never throw.
                    Log.w(TAG, "BP upload failed unexpectedly", e)
                    UploadOutcome.Retryable("Unexpected error: ${reasonOf(e)}")
                }
            }
        }

    /**
     * One authenticated Garmin Connect read for the reverse export (task
     * tefal2garmin-reverse-export-l9k.4) — the ONLY way the export talks to
     * Garmin: the stored DI OAuth2 session, no second login, no second auth
     * client or token store (requirement R6). Never throws;
     * [CancellationException] is rethrown.
     *
     * The reply table: no stored token is [WellnessReply.LoginRequired]
     * without a request; every rotated pair the read runs on is saved
     * through [persistRotatedTokens] the moment the remote reports it —
     * before the request that uses it, so a pair survives even when that
     * request then answers 404 or 429 and the read throws (RS-4 review) —
     * and the sign-out gate holds for each save, so a read in flight during
     * a sign-out cannot resurrect the session. A successful read answers
     * [WellnessReply.Ok] (its final pair is saved only when it differs
     * from the pair the read loaded and was not already reported - one
     * save per pair, none for an unrotated read); HTTP 404 is
     * [WellnessReply.NoData] (nothing recorded is not an error); a rejected
     * token clears the stored tokens and answers [WellnessReply.LoginRequired],
     * exactly like the weigh-in upload path; HTTP 429 is
     * [WellnessReply.RateLimited]; anything else is [WellnessReply.Unavailable]
     * carrying the exception's simple class name and, for a connection error
     * that has one, its HTTP status — never a message (a network failure's
     * names the path) and never a response body.
     */
    suspend fun wellnessGet(path: String): WellnessReply =
        withContext(Dispatchers.IO) {
            try {
                val tokens = tokenStore.load()
                    ?: return@withContext WellnessReply.LoginRequired
                var reported: GarminTokens? = null
                val result = remote.wellnessGet(path, tokens) { rotated ->
                    reported = rotated
                    persistRotatedTokens(rotated)
                }
                if (result.tokens != tokens && result.tokens != reported) persistRotatedTokens(result.tokens)
                WellnessReply.Ok(result.body)
            } catch (e: GarminNotFoundError) {
                WellnessReply.NoData
            } catch (e: GarminAuthError) {
                Log.w(TAG, "Wellness read: auth rejected (${reasonOf(e)}) - clearing stored tokens")
                tokenStore.clear()
                WellnessReply.LoginRequired
            } catch (e: GarminTooManyRequestsError) {
                WellnessReply.RateLimited
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The throwable is left out of the log on purpose: its message
                // may quote a path or, chained, a response body.
                Log.w(TAG, "Wellness read failed: ${failureDetail(e)}")
                WellnessReply.Unavailable(failureDetail(e))
            }
        }

    companion object {
        private const val TAG = "GarminRepository"

        /** One auth client shared by login and upload (the upload 401-refresh uses its session state). */
        private fun defaultRemote(): GarminRemote {
            val authClient = GarminAuthClient()
            return HttpGarminRemote(authClient, GarminUploadClient(authClient))
        }

        /** The `HTTP 500` of a connection error's message, when it carries one. */
        private val HTTP_STATUS = Regex("HTTP \\d{3}")

        /**
         * What a failed wellness read remembers of its exception: the simple
         * class name, plus the HTTP status a [GarminConnectionError]'s
         * message carries. Nothing else of the message — it can name a path
         * or, chained, quote a response — so the reason is safe to log and
         * to keep as a stats detail.
         */
        private fun failureDetail(e: Exception): String {
            val status = (e as? GarminConnectionError)?.message?.let { HTTP_STATUS.find(it)?.value }
            return listOfNotNull(e.javaClass.simpleName, status).joinToString(" ")
        }
    }
}

private fun reasonOf(e: Exception): String =
    e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
