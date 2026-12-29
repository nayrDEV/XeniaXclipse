package com.xeniaxclipse.emu.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xeniaxclipse.emu.backup.VaultStatus
import com.xeniaxclipse.emu.config.ConfigPreset
import com.xeniaxclipse.emu.config.Presets
import com.xeniaxclipse.emu.config.SettingRegistry
import com.xeniaxclipse.emu.config.SettingSpec
import com.xeniaxclipse.emu.config.SettingsSnapshot
import com.xeniaxclipse.emu.emulation.DiagnosticLogsStatus
import com.xeniaxclipse.emu.ui.components.SectionHeader
import com.xeniaxclipse.emu.ui.components.SettingsListBody
import com.xeniaxclipse.emu.update.AppReleaseInfo
import com.xeniaxclipse.emu.update.AppUpdateCheckResult
import java.util.Locale

@Composable
fun SettingsScreen(
    settingsSnapshot: SettingsSnapshot,
    onUpdateSetting: (SettingSpec<*>, Any) -> Unit,
    onApplyPreset: (ConfigPreset) -> Unit,
    onResetDefaults: () -> Unit,
    appVersionName: String = "0.3.0-xclipse",
    appUpdateResult: AppUpdateCheckResult? = null,
    isCheckingAppUpdate: Boolean = false,
    appUpdateDownloadProgress: Float? = null,
    onCheckAppUpdate: () -> Unit = {},
    onDownloadAppUpdate: (AppReleaseInfo) -> Unit = {},
    onOpenReleasesPage: (String) -> Unit = {},
    vaultStatus: VaultStatus = VaultStatus(),
    isBackupBusy: Boolean = false,
    onExportFullBackup: () -> Unit = {},
    onImportFullBackup: () -> Unit = {},
    onCreateBackupSnapshotNow: () -> Unit = {},
    onRestoreLatestExternalBackup: () -> Unit = {},
    diagnosticLogsStatus: DiagnosticLogsStatus = DiagnosticLogsStatus(0L, 0, "", 0L),
    isExportingLogs: Boolean = false,
    onExportDiagnosticLogs: () -> Unit = {},
    onClearDiagnosticLogs: () -> Unit = {},
) {
    val logModeEnabled = settingsSnapshot.values[SettingRegistry.KEY_DIAGNOSTIC_LOG_MODE] as? Boolean == true
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .navigationBarsPadding(),
    ) {
        Spacer(Modifier.height(4.dp))
        SectionHeader(
            title = "Presets Xclipse (GPU)",
            subtitle = "Perfis prontos para Exynos/Xclipse • rev=${settingsSnapshot.revision}",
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
            snapshot = settingsSnapshot,
            onValueChange = onUpdateSetting,
        )

        Spacer(Modifier.height(8.dp))
        SectionHeader(
            title = "Backup, Saves & Profiles (Redundante)",
            subtitle = "Proteção automática entre versões + cópia fora do app",
        )
        BackupVaultCard(
            vaultStatus = vaultStatus,
            isBusy = isBackupBusy,
            onExport = onExportFullBackup,
            onImport = onImportFullBackup,
            onSnapshotNow = onCreateBackupSnapshotNow,
            onRestoreExternal = onRestoreLatestExternalBackup,
        )

        Spacer(Modifier.height(12.dp))
        SectionHeader(
            title = "Atualizações do XeniaXclipse (GitHub)",
            subtitle = "Versão instalada: v$appVersionName",
        )
        AppUpdaterCard(
            appVersionName = appVersionName,
            updateResult = appUpdateResult,
            isChecking = isCheckingAppUpdate,
            downloadProgress = appUpdateDownloadProgress,
            onCheckNow = onCheckAppUpdate,
            onDownloadInstall = onDownloadAppUpdate,
            onOpenWeb = onOpenReleasesPage,
        )

        Spacer(Modifier.height(12.dp))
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

@Composable
private fun BackupVaultCard(
    vaultStatus: VaultStatus,
    isBusy: Boolean,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onSnapshotNow: () -> Unit,
    onRestoreExternal: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "Cofre Redundante (3 camadas • SHA-256)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            val dataKb = vaultStatus.totalDataBytes / 1024.0
            val cfgCount = vaultStatus.gameConfigCount + if (vaultStatus.hasGlobalConfig) 1 else 0
            Text(
                text = String.format(
                    Locale.US,
                    "Dados atuais: %d profile(s) • %d save(s) • %d config(s) • %d patch(es) (%.1f KB)",
                    vaultStatus.profileCount,
                    vaultStatus.saveTitleCount,
                    cfgCount,
                    vaultStatus.patchCount,
                    dataKb,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            val mirrorLine = if (vaultStatus.externalMirrorAvailable) {
                "Redundância ATIVA: ${vaultStatus.internalSnapshotCount} snapshot(s) internos + ${vaultStatus.externalSnapshotCount} cópia(s) em Documents/XeniaXclipse/Backups (sobrevive à desinstalação)."
            } else {
                "Cofre interno: ${vaultStatus.internalSnapshotCount} snapshot(s). Conceda acesso a todos os arquivos para ativar espelho externo em Documents/XeniaXclipse/Backups."
            }
            Text(
                text = mirrorLine,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (vaultStatus.latestBackupIso.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Último snapshot: ${vaultStatus.latestBackupIso}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onExport,
                    enabled = !isBusy && vaultStatus.hasLocalUserData,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (isBusy) "Processando..." else "Exportar Tudo (.zip)")
                }
                OutlinedButton(
                    onClick = onImport,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Importar (.zip)")
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onSnapshotNow,
                    enabled = !isBusy && vaultStatus.hasLocalUserData,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Salvar Snapshot Agora")
                }
                if (vaultStatus.latestExternalBackup != null) {
                    OutlinedButton(
                        onClick = onRestoreExternal,
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Restaurar Externo")
                    }
                }
            }
        }
    }
}

@Composable
private fun AppUpdaterCard(
    appVersionName: String,
    updateResult: AppUpdateCheckResult?,
    isChecking: Boolean,
    downloadProgress: Float?,
    onCheckNow: () -> Unit,
    onDownloadInstall: (AppReleaseInfo) -> Unit,
    onOpenWeb: (String) -> Unit,
) {
    val latest = updateResult?.latestRelease
    val updateRelease = if (updateResult?.hasUpdate == true) latest else null
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (updateRelease != null) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = when {
                    updateRelease != null -> "Nova versão disponível: ${updateRelease.tagName}"
                    updateResult != null -> "Atualizado (v$appVersionName)"
                    else -> "Verificar novas releases no GitHub"
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            val subtitle = when {
                updateRelease != null -> {
                    val mb = updateRelease.assetSizeBytes / (1024.0 * 1024.0)
                    val sizeText = if (updateRelease.assetSizeBytes > 0L) String.format(Locale.US, " • %.1f MB", mb) else ""
                    val preview = updateRelease.body.lineSequence()
                        .map { it.trim() }
                        .filter { it.isNotBlank() && !it.startsWith("#") }
                        .take(3)
                        .joinToString("\n")
                    buildString {
                        append("${updateRelease.releaseName} (${updateRelease.publishedAt})$sizeText")
                        if (preview.isNotBlank()) {
                            append("\n")
                            append(preview)
                        }
                        append("\nSaves e configs são salvos automaticamente antes da atualização.")
                    }
                }
                latest != null -> "Última release no GitHub: ${latest.tagName} (${latest.publishedAt})."
                else -> "Consulta nayrDEV/XeniaXclipse e cria backup automático antes de instalar."
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (downloadProgress != null) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { downloadProgress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Baixando APK... ${(downloadProgress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (updateRelease != null && updateRelease.hasApkAsset) {
                    Button(
                        onClick = { onDownloadInstall(updateRelease) },
                        enabled = downloadProgress == null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (downloadProgress != null) "Baixando..." else "Baixar e Instalar APK")
                    }
                } else {
                    Button(
                        onClick = onCheckNow,
                        enabled = !isChecking && downloadProgress == null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (isChecking) "Verificando..." else "Verificar Atualizações")
                    }
                }
                OutlinedButton(
                    onClick = {
                        onOpenWeb(latest?.htmlUrl ?: com.xeniaxclipse.emu.update.GitHubAppUpdater.REPO_RELEASES_WEB_URL)
                    },
                ) {
                    Text("GitHub")
                }
            }
            if (updateRelease != null) {
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = onCheckNow,
                    enabled = !isChecking && downloadProgress == null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (isChecking) "Verificando..." else "Reverificar")
                }
            }
        }
    }
}
