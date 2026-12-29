package com.xeniaxclipse.emu.ui.library

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xeniaxclipse.emu.config.SettingRegistry
import com.xeniaxclipse.emu.config.SettingSpec
import com.xeniaxclipse.emu.config.SettingsSnapshot
import com.xeniaxclipse.emu.library.GameEntry
import com.xeniaxclipse.emu.ui.components.SectionHeader
import com.xeniaxclipse.emu.ui.components.SettingsListBody
import com.xeniaxclipse.emu.ui.components.StatusPill
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    games: List<GameEntry>,
    folders: List<String>,
    isScanning: Boolean,
    hasStoragePermission: Boolean,
    configRevision: Long,
    onRequestStoragePermission: () -> Unit,
    onRescan: () -> Unit,
    onAddFolder: (String) -> Unit,
    onLaunchGame: (GameEntry) -> Unit,
    getGameSettingsSnapshot: (List<SettingSpec<*>>, String) -> SettingsSnapshot,
    onUpdateGameSetting: (SettingSpec<*>, Any, String) -> Unit,
    onClearGameOverride: (SettingSpec<*>, String) -> Unit,
    onClearAllGameOverrides: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var showAddFolderDialog by rememberSaveable { mutableStateOf(false) }
    var perGameTargetPath by rememberSaveable { mutableStateOf<String?>(null) }
    val perGameTarget = remember(games, perGameTargetPath) {
        perGameTargetPath?.let { path -> games.firstOrNull { it.path == path } }
    }

    val filteredGames = remember(games, query) {
        val needle = query.trim().lowercase(Locale.US)
        if (needle.isEmpty()) games
        else games.filter {
            it.displayName.lowercase(Locale.US).contains(needle) ||
                it.titleId.lowercase(Locale.US).contains(needle)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Spacer(Modifier.height(4.dp))
            SectionHeader(
                title = "Biblioteca Xbox 360",
                subtitle = "${games.size} título(s) • ${folders.size} pasta(s) monitorada(s)",
            )
        }

        if (!hasStoragePermission) {
            item {
                PermissionCard(onRequestStoragePermission = onRequestStoragePermission)
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Buscar por nome ou Title ID") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = onRescan, enabled = !isScanning) {
                    if (isScanning) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("↻")
                    }
                }
                OutlinedButton(onClick = { showAddFolderDialog = true }) {
                    Text("+ Pasta")
                }
            }
        }

        if (filteredGames.isEmpty() && !isScanning) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Nenhum jogo encontrado ainda",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Conceda acesso aos arquivos ou adicione a pasta com seus jogos (.iso, .zar, default.xex ou GOD).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        items(filteredGames, key = { it.path }) { game ->
            GameRowCard(
                game = game,
                onPlay = { onLaunchGame(game) },
                onSettings = { perGameTargetPath = game.path },
            )
        }

        item { Spacer(Modifier.height(16.dp)) }
    }

    if (showAddFolderDialog) {
        AddFolderDialog(
            onDismiss = { showAddFolderDialog = false },
            onConfirm = { path ->
                onAddFolder(path)
                showAddFolderDialog = false
            },
        )
    }

    val selectedGame = perGameTarget
    if (selectedGame != null && selectedGame.titleId.isNotBlank()) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            sheetState = sheetState,
            onDismissRequest = { perGameTargetPath = null },
        ) {
            val perGameSpecs = remember { SettingRegistry.all.filter { it.perGameAllowed } }
            val perGameSnapshot = remember(configRevision, selectedGame.titleId) {
                getGameSettingsSnapshot(perGameSpecs, selectedGame.titleId)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(selectedGame.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Title ID ${selectedGame.titleId} • rev=${perGameSnapshot.revision}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { onClearAllGameOverrides(selectedGame.titleId) }) {
                        Text("Limpar tudo")
                    }
                }
                Spacer(Modifier.height(8.dp))
                SettingsListBody(
                    specs = perGameSpecs,
                    snapshot = perGameSnapshot,
                    onValueChange = { spec, value -> onUpdateGameSetting(spec, value, selectedGame.titleId) },
                    onClearOverride = { spec -> onClearGameOverride(spec, selectedGame.titleId) },
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun PermissionCard(onRequestStoragePermission: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text("Acesso aos arquivos necessário", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("Permita leitura em /sdcard/game para carregar ISOs e drivers RADV.", style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = onRequestStoragePermission) {
                Text("Autorizar")
            }
        }
    }
}

@Composable
private fun GameRowCard(
    game: GameEntry,
    onPlay: () -> Unit,
    onSettings: () -> Unit,
) {
    val iconBitmap = remember(game.iconPath) {
        if (game.iconPath.isNotBlank() && File(game.iconPath).exists()) {
            runCatching { BitmapFactory.decodeFile(game.iconPath)?.asImageBitmap() }.getOrNull()
        } else null
    }

    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onPlay),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                if (iconBitmap != null) {
                    Image(
                        bitmap = iconBitmap,
                        contentDescription = game.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        text = game.format.badgeLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = game.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusPill(text = game.format.badgeLabel)
                    if (game.titleId.isNotBlank()) {
                        StatusPill(text = game.titleId)
                    }
                    if (game.fileSizeBytes > 0L) {
                        val sizeMb = game.fileSizeBytes / (1024.0 * 1024.0)
                        val label = if (sizeMb >= 1024.0) String.format(Locale.US, "%.1f GB", sizeMb / 1024.0) else String.format(Locale.US, "%.0f MB", sizeMb)
                        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            if (game.titleId.isNotBlank()) {
                OutlinedButton(onClick = onSettings, modifier = Modifier.padding(end = 6.dp)) {
                    Text("⚙")
                }
            }
            Button(onClick = onPlay) {
                Text("▶")
            }
        }
    }
}

@Composable
private fun AddFolderDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var path by remember { mutableStateOf("/sdcard/game/XBOX 360") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Adicionar pasta de jogos") },
        text = {
            OutlinedTextField(
                value = path,
                onValueChange = { path = it },
                label = { Text("Caminho absoluto") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(onClick = { onConfirm(path) }) { Text("Adicionar") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
    )
}
