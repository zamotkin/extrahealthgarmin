package com.zamotkin.extrahealthgarmin.ui.kit.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Collapsible note (task ui-settings-restructure, epic
 * minimalist-ui-restructure): a quiet title row (title + chevron) whose
 * long [content] is revealed by tapping the header — collapsed by default,
 * the expansion surviving configuration changes via [rememberSaveable].
 * Deliberately quiet motion: the reveal is a plain size animation, nothing
 * expressive.
 *
 * [action] is the epic's anti-pattern guard: an always-visible row under
 * the header, OUTSIDE the collapse. The Health Connect permission notes
 * use it for their tap-to-allow line — an ungranted permission's grant
 * action must never hide behind a disclosure, while the long explanation
 * text may. Null once the action no longer applies (permission granted):
 * the note then collapses to its quiet title.
 */
@Composable
fun InfoNote(
    title: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
            )
            Icon(
                imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        action?.invoke()
        if (expanded) {
            Column(content = content)
        }
    }
}
