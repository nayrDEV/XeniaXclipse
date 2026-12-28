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
import androidx.compose.material3.Button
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
import com.xeniaxclipse.emu.emulation.DiagnosticLogsStatus
import com.xeniaxclipse.emu.ui.components.SectionHeader
import com.xeniaxclipse.emu.ui.components.SettingsListBody
import java.util.Locale

@Composable
fun SettingsScreen(
    configRevision: Long,
    getSetting: (SettingSpec<*>) -> Any,
    onUpdateSetting: (SettingSpec<*>, Any) -> Unit,
    onApplyPreset: (ConfigPreset) -> Unit,
    onResetDefaults: () -> Unit,
    diagnosticLogsStatus: DiagnosticLogsStatus = DiagnosticLogsStatus(0L, 0, "", 0L),
    isExportingLogs: Boolean = false,
    onExportDiagnosticLogs: () -> Unit = {},
    onClearDiagnosticLogs: () -> Unit = {},
) {
    // Reading configRevision keeps Compose recomposing cleanly on disk-backed writes.
    val revMarker = configRevision
    val logModeSpec = SettingRegistry.byId(SettingRegistry.KEY_DIAGNOSTIC_LOG_MODE)
    val logModeEnabled = logModeSpec?.let { getSetting(it) as? Boolean } == true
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

        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (logModeEnabled) {
                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(
                    text = if (logModeEnabled) "Modo Log ATIVO — pronto para capturar" else "Exportar Pacote de Logs (.zip)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "1. Ligue o Modo Log acima • 2. Jogue 30–60s na cena lenta/bugada • 3. Saia do jogo e toque em Exportar para enviar GPU, CPU por thread, xe.log e configs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                val statusLine = if (diagnosticLogsStatus.hasAnyLogs) {
                    val totalMb = diagnosticLogsStatus.totalBytes / (1024.0 * 1024.0)
                    val tidHint = diagnosticLogsStatus.latestSessionTitleId
                        .takeIf { it.isNotBlank() && it != "UNKNOWN" }
                        ?.let { " • último: $it" }
                        .orEmpty()
                    String.format(
                        Locale.US,
                        "Capturados: %d sessão(ões) + xe.log (%.2f MB)%s",
                        diagnosticLogsStatus.sessionCount,
                        totalMb,
                        tidHint,
                    )
                } else {
                    "Nenhum log gravado ainda."
                }
                Text(
                    text = statusLine,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onExportDiagnosticLogs,
                        enabled = !isExportingLogs && diagnosticLogsStatus.hasAnyLogs,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (isExportingLogs) "Empacotando..." else "Exportar / Compartilhar .zip")
                    }
                    OutlinedButton(
                        onClick = onClearDiagnosticLogs,
                        enabled = !isExportingLogs && diagnosticLogsStatus.hasAnyLogs,
                    ) {
                        Text("Limpar")
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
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
