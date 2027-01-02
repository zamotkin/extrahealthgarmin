package com.zamotkin.extrahealthgarmin.health

import com.zamotkin.extrahealthgarmin.data.BloodPressureRemote
import com.zamotkin.extrahealthgarmin.data.ExistingWeighIns
import com.zamotkin.extrahealthgarmin.data.GarminBloodPressureRepository
import com.zamotkin.extrahealthgarmin.data.GarminHydrationRepository
import com.zamotkin.extrahealthgarmin.data.GarminRemote
import com.zamotkin.extrahealthgarmin.data.GarminRepository
import com.zamotkin.extrahealthgarmin.data.GarminUploadOrchestrator
import com.zamotkin.extrahealthgarmin.data.HydrationRemote
import com.zamotkin.extrahealthgarmin.data.LoginStatus
import com.zamotkin.extrahealthgarmin.data.ProfileHeight
import com.zamotkin.extrahealthgarmin.data.UploadOutcome
import com.zamotkin.extrahealthgarmin.garmin.ApiGetResult
import com.zamotkin.extrahealthgarmin.garmin.BpUploadJournal
import com.zamotkin.extrahealthgarmin.garmin.GarminBloodPressureReading
import com.zamotkin.extrahealthgarmin.garmin.GarminTokenStore
import com.zamotkin.extrahealthgarmin.garmin.GarminTokens
import com.zamotkin.extrahealthgarmin.garmin.GarminWeighInRecord
import com.zamotkin.extrahealthgarmin.garmin.JournalPersistence
import com.zamotkin.extrahealthgarmin.garmin.LoginResult
import com.zamotkin.extrahealthgarmin.garmin.MfaClientState
import com.zamotkin.extrahealthgarmin.garmin.TokenCrypto
import com.zamotkin.extrahealthgarmin.garmin.TokenPersistence
import com.zamotkin.extrahealthgarmin.garmin.UploadJournal
import com.zamotkin.extrahealthgarmin.garmin.UploadResult
import com.zamotkin.extrahealthgarmin.omron.BloodPressureReading
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * The blood-pressure and hydration passes respect Sign out (security review
 * of 3.5.0): both gateways used to save their rotated tokens through their
 * own [GarminTokenStore], outside the sign-out gate of
 * [GarminRepository.persistRotatedTokens] - a pass that had loaded its tokens
 * before the user tapped Sign out wrote them back afterwards and resurrected
 * the session. [RealHealthSyncFacade] hands both gateways that gate
 * ([rotatedTokenPersister]), which is what the production wiring reaches
 * through [HealthSyncWiring.garminRepository].
 *
 * Plain JVM: the facade's own passes stop at `HealthConnectSource.create`
 * (no Health Connect here), so the behaviour is pinned one level down - the
 * real [GarminRepository] over an unused fake remote, and each real gateway
 * over a fake remote that signs out in the middle of the pass - and the
 * facade's wiring is pinned as source text, the way the other wiring tests
 * pin what cannot run on this JVM. Every value below is synthetic.
 */
class HealthSyncFacadeTokenGateTest {

    private class Persistence : TokenPersistence {
        var stored: String? = null
        override fun read() = stored
        override fun write(value: String) { stored = value }
        override fun remove() { stored = null }
    }

    private class PlainCrypto : TokenCrypto {
        override fun encrypt(plaintext: String) = plaintext
        override fun decrypt(stored: String) = stored
    }

    private object NoJournal : JournalPersistence {
        override fun load(): String? = null
        override fun save(json: String) {}
    }

    /** The remote of the real repository: nothing is ever asked of it - the repository stands for its sign-out gate only. */
    private object UnusedRemote : GarminRemote {
        private fun unexpected(): Nothing = error("the gate test never calls the remote")
        override suspend fun login(email: String, password: String): LoginResult = unexpected()
        override suspend fun resumeLogin(clientState: MfaClientState, code: String): GarminTokens = unexpected()
        override suspend fun uploadWeighIns(records: List<GarminWeighInRecord>, tokens: GarminTokens): UploadResult = unexpected()
        override suspend fun fetchExistingWeighIns(from: LocalDate, to: LocalDate, tokens: GarminTokens): ExistingWeighIns = unexpected()
        override suspend fun fetchProfileHeightMeters(tokens: GarminTokens): ProfileHeight = unexpected()
        override suspend fun uploadBloodPressure(records: List<BloodPressureReading>, tokens: GarminTokens): UploadResult = unexpected()
        override fun logout() = unexpected()
    }

    /** A test fake of the uploader seam: no [GarminRepository], so no gate. */
    private object FakeUploader : GarminUploadOrchestrator {
        override suspend fun login(email: String, password: String, mfaCode: String?): LoginStatus = error("not used")
        override suspend fun uploadNewRecords(records: List<GarminWeighInRecord>): UploadOutcome = error("not used")
        override fun hasStoredToken(): Boolean = false
        override fun signOut() {}
    }

    private val tokens = GarminTokens("di", "refresh", "client")
    private val refreshed = GarminTokens("di2", "refresh2", "client")

    /** A token store with a session, shared by the repository and the gateway under test - exactly what production wires. */
    private fun signedInStore(): GarminTokenStore = GarminTokenStore(Persistence(), PlainCrypto()).apply { save(tokens) }

    private fun repository(tokenStore: GarminTokenStore): GarminRepository =
        GarminRepository(
            remote = UnusedRemote,
            tokenStore = tokenStore,
            journal = UploadJournal(NoJournal),
            bpJournal = BpUploadJournal(NoJournal)
        )

    // 21:31 local (-06:00) = 03:31Z next day.
    private val reading = HcBloodPressure("a", 1_792_639_860_000, -6 * 3600, 120, 80)
    private val log = HydrationLog("2026-10-21", "2026-10-21T21:30:00.0", 250.0)

    @Test
    fun `the_pressure_and_hydration_gateways_save_tokens_through_the_shared_repository_s_gate`() = runTest {
        // Blood pressure: the range read rotates the pair, and the user signs
        // out while the pass is in flight; the heart-rate read then finds no
        // pulse, so the pass ends with the rotated pair in hand.
        val bpStore = signedInStore()
        val bpRepository = repository(bpStore)
        var bpSignedOut = false
        val bpRemote = object : BloodPressureRemote {
            override suspend fun apiGet(tokens: GarminTokens, path: String): ApiGetResult {
                if (!bpSignedOut) {
                    bpSignedOut = true
                    bpRepository.signOut()
                }
                return ApiGetResult(if (path.contains("bloodpressure")) """{"measurementSummaries":[]}""" else """{"heartRateValues":[]}""", refreshed)
            }

            override suspend fun uploadBloodPressure(readings: List<GarminBloodPressureReading>, tokens: GarminTokens): GarminTokens =
                refreshed
        }
        val persistBp = rotatedTokenPersister(bpRepository)
        assertTrue("the shared repository answers a gate", persistBp != null)
        val bloodPressure = GarminBloodPressureRepository(bpRemote, bpStore, persistBp!!)

        bloodPressure.upload(listOf(reading))

        assertNull("a sign-out during the blood-pressure pass leaves the tokens cleared", bpStore.load())

        // Hydration: the first log call rotates the pair after the same sign-out.
        val hydrationStore = signedInStore()
        val hydrationRepository = repository(hydrationStore)
        var hydrationSignedOut = false
        val hydrationRemote = HydrationRemote { _, _, _ ->
            if (!hydrationSignedOut) {
                hydrationSignedOut = true
                hydrationRepository.signOut()
            }
            ApiGetResult("{}", refreshed)
        }
        val persistHydration = rotatedTokenPersister(hydrationRepository)
        assertTrue("the shared repository answers a gate", persistHydration != null)
        val hydration = GarminHydrationRepository(hydrationRemote, hydrationStore, persistHydration!!)

        hydration.send(listOf(log))

        assertNull("a sign-out during the hydration pass leaves the tokens cleared", hydrationStore.load())
    }

    /** The gate lets a pass that ends before any sign-out keep its rotated pair, exactly like the repository's own uploads. */
    @Test
    fun `the_shared_gate_still_saves_the_rotated_pair_when_nobody_signed_out`() = runTest {
        val tokenStore = signedInStore()
        val repository = repository(tokenStore)
        val persistTokens = rotatedTokenPersister(repository)!!
        val remote = HydrationRemote { _, _, _ -> ApiGetResult("{}", refreshed) }

        GarminHydrationRepository(remote, tokenStore, persistTokens).send(listOf(log))

        assertEquals(refreshed, tokenStore.load())
    }

    /** A test fake has no gate: the facade must leave such a gateway its own token store, as before. */
    @Test
    fun `a_fake_uploader_answers_no_gate`() {
        assertNull(rotatedTokenPersister(FakeUploader))
    }

    /**
     * Pins the production wiring as source text: both of the real facade's
     * passes take the gate from [rotatedTokenPersister] over the same
     * `uploaderProvider()` the weigh-in pass uses, and build their gateway
     * behind it.
     */
    @Test
    fun `the_real_facade_hands_both_gateways_the_shared_repository_s_gate`() {
        val source = File(
            requireNotNull(System.getProperty("user.dir")),
            "src/main/java/com/zamotkin/extrahealthgarmin/health/HealthSyncFacade.kt"
        ).readText()
        fun bodyOf(name: String): String {
            val open = source.indexOf("override suspend fun $name(")
            assertTrue("the facade must still override $name", open >= 0)
            return source.substring(open, source.indexOf("\n    }", open))
        }
        listOf(
            "syncBloodPressure" to "GarminBloodPressureRepository(context, persistTokens)",
            "syncHydration" to "GarminHydrationRepository(context, persistTokens)"
        ).forEach { (name, gatedConstructor) ->
            val body = bodyOf(name)
            assertTrue("$name must take the gate of the shared repository: $PERSISTER_CALL", PERSISTER_CALL in body)
            assertTrue("$name must build its gateway behind that gate: $gatedConstructor", gatedConstructor in body)
        }
    }

    private companion object {
        /** What both passes hand their gateway's token save over to. */
        const val PERSISTER_CALL = "rotatedTokenPersister(uploaderProvider())"
    }
}
