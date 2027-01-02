package com.zamotkin.extrahealthgarmin.data

import android.content.Context
import android.util.Log
import com.zamotkin.extrahealthgarmin.garmin.ApiGetResult
import com.zamotkin.extrahealthgarmin.garmin.GarminAuthClient
import com.zamotkin.extrahealthgarmin.garmin.GarminTokenStore
import com.zamotkin.extrahealthgarmin.garmin.GarminTokens
import com.zamotkin.extrahealthgarmin.garmin.KeystoreAesCrypto
import com.zamotkin.extrahealthgarmin.garmin.SharedPreferencesTokenPersistence
import com.zamotkin.extrahealthgarmin.health.HydrationGateway
import com.zamotkin.extrahealthgarmin.health.HydrationLog
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** Network seam for [GarminHydrationRepository] (fakes in unit tests). */
internal fun interface HydrationRemote {
    suspend fun apiPutJson(tokens: GarminTokens, path: String, json: String): ApiGetResult
}

/**
 * Garmin side of hydration sync: one PUT to the daily hydration log per
 * entry (python-garminconnect's add_hydration_data endpoint), in order, stopping
 * at the first failure. Never throws.
 *
 * The pass's rotated tokens are saved once after its calls, through
 * [persistTokens] - in production the sign-out gate of the shared
 * [GarminRepository] (security review of 3.5.0: a pass that loaded its tokens
 * before a sign-out must not write them back), through the repository's own
 * token store otherwise.
 */
class GarminHydrationRepository internal constructor(
    private val remote: HydrationRemote,
    private val tokenStore: GarminTokenStore,
    /** Where the pass's rotated tokens are saved; the shared repository's sign-out gate in production, handed in by `RealHealthSyncFacade`. */
    private val persistTokens: (GarminTokens) -> Unit = { tokenStore.save(it) }
) : HydrationGateway {

    constructor(context: Context) : this(
        remote = productionRemote(),
        tokenStore = productionTokenStore(context)
    )

    /** Production construction behind [persistTokens] - the shared repository's sign-out gate. */
    constructor(context: Context, persistTokens: (GarminTokens) -> Unit) : this(
        remote = productionRemote(),
        tokenStore = productionTokenStore(context),
        persistTokens = persistTokens
    )

    override suspend fun send(logs: List<HydrationLog>): Int {
        var tokens = tokenStore.load() ?: return 0
        var sent = 0
        try {
            for (log in logs) {
                val body = JSONObject()
                    .put("calendarDate", log.calendarDate)
                    .put("timestampLocal", log.timestampLocal)
                    .put("valueInML", log.valueMl)
                tokens = remote.apiPutJson(tokens, LOG_PATH, body.toString()).tokens
                sent++
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Auth problems included: the weigh-in pass owns token clearing and the sign-in alert.
            Log.w(TAG, "Hydration: log call failed after $sent of ${logs.size}; the rest wait", e)
        }
        persistTokens(tokens)
        Log.d(TAG, "Hydration: $sent of ${logs.size} log call(s) sent")
        return sent
    }

    private companion object {
        const val TAG = "GarminHydration"
        const val LOG_PATH = "/usersummary-service/usersummary/hydration/log"

        /** The auth client the log calls run on. */
        private fun productionRemote(): HydrationRemote = GarminAuthClient().let { auth -> HydrationRemote(auth::apiPutJson) }

        /** The stored session of this device, read by every pass and written only through [persistTokens]. */
        private fun productionTokenStore(context: Context): GarminTokenStore =
            GarminTokenStore(SharedPreferencesTokenPersistence(context), KeystoreAesCrypto())
    }
}
