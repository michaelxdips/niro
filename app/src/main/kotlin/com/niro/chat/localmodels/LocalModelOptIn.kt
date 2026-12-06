package com.niro.chat.localmodels

import com.niro.chat.data.AppSettings
import com.niro.chat.data.SettingsStore

/** Normalize both fields together; a cloud selection must survive a local opt-out. */
internal fun AppSettings.reconcileLocalModelSelection(): AppSettings =
    if (!localModelsEnabled && activeProviderId == LocalModelsAccess.PROVIDER_ID) {
        copy(activeProviderId = null, activeModelId = null)
    } else this

internal suspend fun SettingsStore.setLocalModelsEnabled(enabled: Boolean) {
    updateSettings { it.copy(localModelsEnabled = enabled).reconcileLocalModelSelection() }
}
