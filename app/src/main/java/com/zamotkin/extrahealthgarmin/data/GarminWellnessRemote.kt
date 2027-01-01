package com.zamotkin.extrahealthgarmin.data

import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessReply
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessRemote

/**
 * [WellnessRemote] over the process-wide [GarminRepository] (task
 * tefal2garmin-reverse-export-l9k.4): the one line that lets the reverse
 * export engine ([com.zamotkin.extrahealthgarmin.health.ReverseSync]) depend
 * on the `garmin/wellness` contract and never on the repository type — the
 * engine stays pure of tokens, of the sign-out gate and of the data layer,
 * and every Garmin read still goes through [GarminRepository.wellnessGet],
 * the single door with the never-throw and token rules. Built only by
 * [com.zamotkin.extrahealthgarmin.health.HealthSyncWiring.reverseSync].
 */
internal class GarminWellnessRemote(private val repository: GarminRepository) : WellnessRemote {

    override suspend fun get(path: String): WellnessReply = repository.wellnessGet(path)
}
