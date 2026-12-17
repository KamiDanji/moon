package dev.kamidanji.moon.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/**
 * A wrapping group of selectable chips. Used for both single choice (the caller replaces the selection in
 * [onToggle]) and multiple choice (the caller adds or removes the option).
 *
 * Each chip gets the test tag `"<tagPrefix>_<index>"`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> MoonChipGroup(
    options: List<T>,
    selected: Set<T>,
    label: @Composable (T) -> String,
    onToggle: (T) -> Unit,
    tagPrefix: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(MoonSpacing.Small),
        verticalArrangement = Arrangement.spacedBy(MoonSpacing.Small / 2),
    ) {
        options.forEachIndexed { index, option ->
            FilterChip(
                selected = option in selected,
                onClick = { onToggle(option) },
                enabled = enabled,
                label = { Text(label(option)) },
                modifier = Modifier.testTag("${tagPrefix}_$index"),
            )
        }
    }
}
