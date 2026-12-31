package com.zamotkin.extrahealthgarmin.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * The sources-list naming rule (task
 * tefal2garmin-ui-shared-rendering-layer-ucq, epic
 * minimalist-ui-restructure), previously copy-pasted in five screens: BLE
 * sources (a stored Bluetooth address) are named after their device;
 * singleton sources have no device identity and go by the type's localized
 * display name, with the stored name as the last-resort fallback when the
 * type is unknown.
 */

/**
 * Pure half of the rule - JVM-testable. Returns the device name for BLE
 * sources (verbatim - unicode and emoji pass through), or `null` for
 * singletons and blank device names: the caller resolves the type's display
 * name in the null case, where string resources resolve.
 */
fun sourceDeviceNameOrNull(address: String?, name: String): String? =
    if (address == null) null else name.takeIf { it.isNotBlank() }

/**
 * Composable half: the full user-visible name. [typeDisplayNameRes] is the
 * source type's `displayNameRes` (null when the type is unknown).
 */
@Composable
fun sourceDisplayName(address: String?, name: String, typeDisplayNameRes: Int?): String =
    sourceDeviceNameOrNull(address, name)
        ?: typeDisplayNameRes?.let { stringResource(it) }
        ?: name
