package com.xeniaxclipse.emu.core

import android.app.Application as AndroidApplication
import xendroid.compose.Application

class XeniaXclipseApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        if (isMainUiProcess()) {
            container.driverRepository.checkAndApplyBootCanaryRollback()
        }
    }

    private fun isMainUiProcess(): Boolean {
        val processName = AndroidApplication.getProcessName()
        return processName == packageName
    }
}
