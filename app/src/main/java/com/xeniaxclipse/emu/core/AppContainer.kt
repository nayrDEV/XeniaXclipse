package com.xeniaxclipse.emu.core

import android.content.Context
import com.xeniaxclipse.emu.backup.BackupVaultManager
import com.xeniaxclipse.emu.config.ConfigRepository
import com.xeniaxclipse.emu.driver.DriverRepository
import com.xeniaxclipse.emu.library.GameLibraryRepository

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val deviceSummary: DeviceSummary by lazy { DeviceCapabilities.probe(appContext) }
    val configRepository: ConfigRepository by lazy { ConfigRepository.fromApp(appContext) }
    val driverRepository: DriverRepository by lazy { DriverRepository.fromApp(appContext, configRepository) }
    val gameLibraryRepository: GameLibraryRepository by lazy { GameLibraryRepository.fromApp(appContext) }
    val backupVaultManager: BackupVaultManager by lazy {
        BackupVaultManager(storageRoot = configRepository.storageRoot)
    }
}
