package com.zamotkin.extrahealthgarmin.ui.kit.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.zamotkin.extrahealthgarmin.ui.common.BloodPressureCategory
import com.zamotkin.extrahealthgarmin.ui.kit.theme.LocalEhgBpCategoryColors

/**
 * A reading's AHA/ACC 2017 blood-pressure category as a small quiet circle
 * (owner request: category dots on the Measurements readings-list rows;
 * extracted from MeasurementsScreen so the Home tab's latest-reading block
 * shares one implementation): 10 dp of the theme's fixed category palette
 * (light and dark variants in EhgTheme), vertically centered against the
 * reading's values. Color never carries the meaning alone (WCAG 1.4.1) -
 * the dot names the category through its content description, as the
 * Measurements row's badges do for MOV/IHB.
 */
@Composable
fun CategoryDot(
    category: BloodPressureCategory,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(category.labelRes)
    Box(
        modifier = modifier
            .size(CATEGORY_DOT_SIZE)
            .background(category.dotColor(), CircleShape)
            .semantics { contentDescription = description }
    )
}

/** The category's dot color - the fixed semantic palette, never wallpaper tones. */
@Composable
private fun BloodPressureCategory.dotColor(): Color {
    val colors = LocalEhgBpCategoryColors.current
    return when (this) {
        BloodPressureCategory.NORMAL -> colors.normal
        BloodPressureCategory.ELEVATED -> colors.elevated
        BloodPressureCategory.STAGE_1 -> colors.stage1
        BloodPressureCategory.STAGE_2 -> colors.stage2
        BloodPressureCategory.CRISIS -> colors.crisis
    }
}

/** Diameter of the AHA/ACC 2017 category dot. */
private val CATEGORY_DOT_SIZE = 10.dp
