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
 * The data-first hero metric (epic minimalist-ui-restructure, task
 * ui-home-dashboard; reused by the Measurements source cards, task
 * ui-measurements-slim): one big value with its unit, a quiet
 * secondary-metrics line and a timestamp line — sitting directly on the
 * background on Home, inside a card on Measurements.
 *
 * Purely presentational: every label is resolved by the caller, so the
 * component carries no R.string and no formatting logic. The value uses
 * TABULAR FIGURES (`tnum`) so a refreshed value does not jitter
 * horizontally; [valueStyle] picks the typography role (the display role
 * on Home, a headline role in the slimmer cards) and
 * [horizontalAlignment] the block's alignment (centered on Home,
 * start-aligned inside cards). Secondary lines render in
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
    valueStyle: TextStyle = MaterialTheme.typography.displayMedium,
    horizontalAlignment: Alignment.Horizontal = Alignment.CenterHorizontally,
) {
    Column(
        horizontalAlignment = horizontalAlignment,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row {
            Text(
                text = value,
                style = valueStyle.merge(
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
