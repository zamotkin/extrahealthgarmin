package com.zamotkin.extrahealthgarmin.ui.kit.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign

/**
 * Title line of a screen or a section within it. Purely presentational.
 * [subtle] picks the quieter in-screen group variant (titleMedium,
 * onSurfaceVariant - the Settings groups) over the default screen title
 * (task tefal2garmin-ui-shared-rendering-layer-ucq, epic
 * minimalist-ui-restructure: replaces Settings' private GroupHeader).
 */
@Composable
fun SectionHeader(
    text: String,
    modifier: Modifier = Modifier,
    centered: Boolean = false,
    subtle: Boolean = false,
) {
    Text(
        text = text,
        style = if (subtle) {
            MaterialTheme.typography.titleMedium
        } else {
            MaterialTheme.typography.titleLarge
        },
        color = if (subtle) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
        textAlign = if (centered) TextAlign.Center else null,
        modifier = if (centered) modifier.fillMaxWidth() else modifier,
    )
}
