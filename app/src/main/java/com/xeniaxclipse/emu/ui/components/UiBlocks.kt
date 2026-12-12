package com.xeniaxclipse.emu.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xeniaxclipse.emu.config.ChoiceSpec
import com.xeniaxclipse.emu.config.IntSliderSpec
import com.xeniaxclipse.emu.config.SettingCategory
import com.xeniaxclipse.emu.config.SettingRegistry
import com.xeniaxclipse.emu.config.SettingSpec
import com.xeniaxclipse.emu.config.ToggleSpec
import kotlin.math.roundToInt

@Composable
fun SectionHeader(
    title: String,
    subtitle: String = "",
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/**
 * Single Material 3 control renderer reused across Global Settings, Per-Game Sheet, and In-Game Quick Menu.
 */
@Composable
fun SettingControlRow(
    spec: SettingSpec<*>,
    currentValue: Any,
    isOverridden: Boolean = false,
    onValueChange: (Any) -> Unit,
    onClearOverride: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = spec.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    if (spec.restartRequired) {
                        StatusPill(
                            text = "Reinício",
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (isOverridden) {
                        StatusPill(
                            text = "Jogo",
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                if (spec.summary.isNotBlank()) {
                    Text(
                        text = spec.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (spec is ToggleSpec) {
                Switch(
                    checked = currentValue as? Boolean ?: spec.defaultValue,
                    onCheckedChange = { onValueChange(it) },
                )
            }
        }

        if (isOverridden && onClearOverride != null) {
            TextButton(onClick = onClearOverride) {
                Text("Restaurar padrão global", style = MaterialTheme.typography.labelMedium)
            }
        }

        when (spec) {
            is ToggleSpec -> Unit
            is ChoiceSpec<*> -> ChoiceChipsRow(spec = spec, currentValue = currentValue, onSelect = onValueChange)
            is IntSliderSpec -> IntSliderRow(spec = spec, currentValue = currentValue, onChange = onValueChange)
        }
    }
}

@Composable
private fun ChoiceChipsRow(
    spec: ChoiceSpec<*>,
    currentValue: Any,
    onSelect: (Any) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        spec.options.forEach { opt ->
            FilterChip(
                selected = opt.value == currentValue,
                onClick = { onSelect(opt.value) },
                label = { Text(opt.label) },
            )
        }
    }
}

@Composable
private fun IntSliderRow(
    spec: IntSliderSpec,
    currentValue: Any,
    onChange: (Any) -> Unit,
) {
    val intVal = (currentValue as? Int ?: spec.defaultValue).coerceIn(spec.min, spec.max)
    val steps = ((spec.max - spec.min) / spec.step).coerceAtLeast(1) - 1
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Slider(
            value = intVal.toFloat(),
            onValueChange = { raw ->
                val snapped = ((raw - spec.min) / spec.step).roundToInt() * spec.step + spec.min
                val clamped = snapped.coerceIn(spec.min, spec.max)
                if (clamped != intVal) onChange(clamped)
            },
            valueRange = spec.min.toFloat()..spec.max.toFloat(),
            steps = steps.coerceAtLeast(0),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = SettingRegistry.formatValue(spec, intVal),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun SettingsListBody(
    specs: List<SettingSpec<*>>,
    getValue: (SettingSpec<*>) -> Any,
    isOverridden: (SettingSpec<*>) -> Boolean = { false },
    onValueChange: (SettingSpec<*>, Any) -> Unit,
    onClearOverride: ((SettingSpec<*>) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val grouped = specs.groupBy { it.category }
    Column(modifier = modifier.fillMaxWidth()) {
        SettingCategory.entries.forEach { category ->
            val items = grouped[category] ?: return@forEach
            SectionHeader(title = category.title, subtitle = category.subtitle)
            items.forEachIndexed { idx, spec ->
                SettingControlRow(
                    spec = spec,
                    currentValue = getValue(spec),
                    isOverridden = isOverridden(spec),
                    onValueChange = { onValueChange(spec, it) },
                    onClearOverride = onClearOverride?.let { clear -> { clear(spec) } },
                )
                if (idx < items.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
