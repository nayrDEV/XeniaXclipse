package com.xeniaxclipse.emu.ui.drivers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xeniaxclipse.emu.core.DeviceSummary
import com.xeniaxclipse.emu.driver.BootCanaryRecord
import com.xeniaxclipse.emu.driver.DriverProbeState
import com.xeniaxclipse.emu.driver.InstalledDriver
import com.xeniaxclipse.emu.driver.RemoteDriverRelease
import com.xeniaxclipse.emu.ui.components.SectionHeader
import com.xeniaxclipse.emu.ui.components.StatusPill
import java.io.File
import java.util.Locale

@Composable
fun DriversScreen(
    deviceSummary: DeviceSummary,
    activeDriverPath: String,
    installedDrivers: List<InstalledDriver>,
    remoteReleases: List<RemoteDriverRelease>,
    localZipFiles: List<File>,
    rollbackNotice: BootCanaryRecord?,
    isRefreshingCatalog: Boolean,
    downloadProgress: Float?,
    onDismissRollback: () -> Unit,
    onUseSystemDriver: () -> Unit,
    onPickLocalZip: () -> Unit,
    onImportLocalZipFile: (File) -> Unit,
    onRefreshGitHub: () -> Unit,
    onDownloadRelease: (RemoteDriverRelease) -> Unit,
    onProbeDriver: (InstalledDriver) -> Unit,
    onActivateDriver: (InstalledDriver) -> Unit,
    onDeleteDriver: (InstalledDriver) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Spacer(Modifier.height(4.dp))
            HardwareGpuCard(deviceSummary)
        }

        if (rollbackNotice != null) {
            item {
                RollbackBanner(rollbackNotice, onDismissRollback)
            }
        }

        item {
            ActiveDriverCard(
                activeDriverPath = activeDriverPath,
                installed = installedDrivers,
                onUseSystemDriver = onUseSystemDriver,
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onPickLocalZip, modifier = Modifier.weight(1f)) {
                    Text("Importar .zip")
                }
                OutlinedButton(
                    onClick = onRefreshGitHub,
                    enabled = !isRefreshingCatalog,
                    modifier = Modifier.weight(1f),
                ) {
                    if (isRefreshingCatalog) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Atualizar GitHub")
                    }
                }
            }
        }

        if (downloadProgress != null) {
            item {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Baixando pacote RADV (${(downloadProgress * 100).toInt()}%)...",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(progress = { downloadProgress }, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        if (localZipFiles.isNotEmpty()) {
            item {
                SectionHeader("Pacotes .zip detectados em /sdcard", "Toque para importar direto")
            }
            items(localZipFiles, key = { it.absolutePath }) { file ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(file.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                            val sizeMb = file.length() / (1024.0 * 1024.0)
                            Text(String.format(Locale.US, "%.1f MB • %s", sizeMb, file.parent ?: ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button(onClick = { onImportLocalZipFile(file) }) {
                            Text("Importar")
                        }
                    }
                }
            }
        }

        if (installedDrivers.isNotEmpty()) {
            item {
                SectionHeader("Drivers Instalados", "${installedDrivers.size} driver(s) no armazenamento interno")
            }
            items(installedDrivers, key = { it.id }) { driver ->
                InstalledDriverCard(
                    driver = driver,
                    isActive = driver.libraryPath == activeDriverPath,
                    onProbe = { onProbeDriver(driver) },
                    onActivate = { onActivateDriver(driver) },
                    onDelete = { onDeleteDriver(driver) },
                )
            }
        }

        item {
            SectionHeader(
                title = "JimVulkan / radv-xclipse (GitHub)",
                subtitle = "Builds Android Bionic filtrados automaticamente",
            )
        }

        items(remoteReleases, key = { "${it.tagName}:${it.assetName}" }) { release ->
            val alreadyInstalled = installedDrivers.any { it.sourceTag == release.tagName }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(release.releaseName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        val mb = release.assetSizeBytes / (1024.0 * 1024.0)
                        Text(
                            text = String.format(Locale.US, "%s • %.1f MB • %s", release.assetName, mb, release.publishedAt),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = { onDownloadRelease(release) },
                        enabled = downloadProgress == null,
                    ) {
                        Text(if (alreadyInstalled) "Reinstalar" else "Baixar")
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun HardwareGpuCard(device: DeviceSummary) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(device.xclipseChipLabel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${device.deviceName} • SoC ${device.socModel} • ${device.androidVersionLabel}",
                style = MaterialTheme.typography.bodySmall,
            )
            val maxClock = device.gpuMaxClockMhz?.let { " • GPU Max ${it} MHz" }.orEmpty()
            Text(
                text = "Vulkan Sistema: ${device.gpuDeviceNameVk}$maxClock • /dev/sgpu=${device.hasSgpuNode}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun RollbackBanner(record: BootCanaryRecord, onDismiss: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "BootCanary: '${record.activeDriverName}' falhou antes do 1º quadro; revertido com segurança.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}

@Composable
private fun ActiveDriverCard(
    activeDriverPath: String,
    installed: List<InstalledDriver>,
    onUseSystemDriver: () -> Unit,
) {
    val active = installed.firstOrNull { it.libraryPath == activeDriverPath }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Driver Ativo na GPU", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(
                    text = active?.displayName ?: "Driver Nativo do Sistema (Samsung)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (active != null) {
                OutlinedButton(onClick = onUseSystemDriver) {
                    Text("Usar Sistema")
                }
            }
        }
    }
}

@Composable
private fun InstalledDriverCard(
    driver: InstalledDriver,
    isActive: Boolean,
    onProbe: () -> Unit,
    onActivate: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(driver.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("v${driver.driverVersion} • ${driver.author}", style = MaterialTheme.typography.bodySmall)
                }
                val probeLabel = when (driver.probeState) {
                    DriverProbeState.PASSED -> "Probe OK (${driver.probedVulkanApi})"
                    DriverProbeState.FAILED -> "Probe Falhou"
                    DriverProbeState.UNVERIFIED -> "Não testado"
                }
                StatusPill(text = if (isActive) "ATIVO • $probeLabel" else probeLabel)
            }
            if (driver.probedGpuName.isNotBlank() || driver.probeMessage.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = listOf(driver.probedGpuName, driver.probeMessage).filter { it.isNotBlank() }.joinToString(" — "),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onProbe) { Text("Testar Vulkan") }
                if (!isActive) {
                    Button(onClick = onActivate) { Text("Ativar") }
                }
                TextButton(onClick = onDelete) { Text("Excluir") }
            }
        }
    }
}
