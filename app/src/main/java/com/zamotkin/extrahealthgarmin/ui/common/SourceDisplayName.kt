package com.zamotkin.extrahealthgarmin.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * The connected-source naming rule (task
 * tefal2garmin-ui-shared-rendering-layer-ucq, epic
 * minimalist-ui-restructure; inverted by owner request: "OMRON M7 is the
 * main thing, and BLE_... is service information — make it smaller"),
 * previously copy-pasted in five screens and then led with the raw BLE
 * device name everywhere. The two-level model below flips that: the
 * PRIMARY line is the type's localized human name ("Omron M7 Intelli IT")
 * for BLE and singleton sources alike, and the raw BLE identity (device
 * name, or the MAC address when the name is blank) is demoted to the
 * quieter SECONDARY line — service information, never the title. The
 * add-source SCAN list is deliberately outside this rule: during scanning
 * the advertised BLE name IS the identifier. Stored source data never
 * changes — presentation only.
 */

/**
 * The two-level user-visible name of one connected source: [primary] is
 * the prominent title line, [secondary] the quiet service line under it
 * (`null` when the source has no device identity to demote — render the
 * primary line alone then).
 */
data class SourceNameUi(
    val primary: String,
    val secondary: String?,
)

/**
 * Pure half of the rule - JVM-testable. The SERVICE identity line of a BLE
 * source: the raw advertised device name (verbatim - unicode and emoji
 * pass through), or the Bluetooth address when the name is blank. `null`
 * for singleton sources (no device identity to demote).
 */
fun sourceServiceIdentity(address: String?, name: String): String? =
    if (address == null) null else name.takeIf { it.isNotBlank() } ?: address

/**
 * Composable half: the full user-visible name pair. [typeDisplayNameRes]
 * is the source type's `displayNameRes` (null when the type is unknown) -
 * its localized display name is the primary line for every source shape,
 * with the stored name as the last-resort fallback when the type is
 * unknown; [sourceServiceIdentity] supplies the secondary line, suppressed
 * when the fallback already renders that very string (the same text twice
 * says nothing twice).
 */
@Composable
fun sourceNameUi(address: String?, name: String, typeDisplayNameRes: Int?): SourceNameUi {
    val primary = typeDisplayNameRes?.let { stringResource(it) } ?: name
    val service = sourceServiceIdentity(address, name)
    return SourceNameUi(
        primary = primary,
        secondary = service?.takeIf { it != primary },
    )
}
