package com.zamotkin.extrahealthgarmin.ui.kit.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/**
 * The data-first hero of the Home dashboard (epic
 * minimalist-ui-restructure, task ui-home-dashboard): one big value with
 * its unit, a quiet secondary-metrics line and a timestamp line — sitting
 * directly on the background, never inside a card.
 *
 * Purely presentational: every label is resolved by the caller, so the
 * component carries no R.string and no formatting logic. The value uses
 * the display role with TABULAR FIGURES (`tnum`) so a refreshed weight
 * does not jitter horizontally; secondary lines render in
 * onSurfaceVariant. All colors are theme roles — contrast holds in light
 * and dark by construction.
 */
@Composable
fun HeroMetric(
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    secondaryLine: String? = null,
    timestampLine: String? = null,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row {
            Text(
                text = value,
                style = MaterialTheme.typography.displayMedium.merge(
                    TextStyle(fontFeatureSettings = "tnum")
                ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.alignByBaseline(),
            )
            if (unit != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = unit,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
        if (secondaryLine != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = secondaryLine,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (timestampLine != null) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = timestampLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
