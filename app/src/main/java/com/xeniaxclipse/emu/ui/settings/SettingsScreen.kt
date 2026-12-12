package com.xeniaxclipse.emu.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xeniaxclipse.emu.config.ConfigPreset
import com.xeniaxclipse.emu.config.Presets
import com.xeniaxclipse.emu.config.SettingRegistry
import com.xeniaxclipse.emu.config.SettingSpec
import com.xeniaxclipse.emu.ui.components.SectionHeader
import com.xeniaxclipse.emu.ui.components.SettingsListBody

@Composable
fun SettingsScreen(
    configRevision: Long,
    getSetting: (SettingSpec<*>) -> Any,
    onUpdateSetting: (SettingSpec<*>, Any) -> Unit,
    onApplyPreset: (ConfigPreset) -> Unit,
    onResetDefaults: () -> Unit,
) {
    // Reading configRevision keeps Compose recomposing cleanly on disk-backed writes.
    val revMarker = configRevision
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        SectionHeader(
            title = "Presets Xclipse (GPU)",
            subtitle = "Perfis prontos para Exynos/Xclipse • rev=$revMarker",
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Presets.all.forEach { preset ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    onClick = { onApplyPreset(preset) },
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(preset.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(preset.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        SettingsListBody(
            specs = SettingRegistry.all,
            getValue = getSetting,
            onValueChange = onUpdateSetting,
        )

        OutlinedButton(
            onClick = onResetDefaults,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Restaurar todos os padrões")
        }
        Spacer(Modifier.height(24.dp))
    }
}
