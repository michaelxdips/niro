package com.niro.chat.localmodels

import com.niro.chat.ui.settings.LocalModelsState
import com.niro.provider.local.LocalProviderFactory
import com.niro.provider.local.LocalProviderStart

/** The app's local picker must use this gate instead of an ungated settings snapshot. */
class LocalModelsPicker(private val factory: LocalProviderFactory = LocalProviderFactory()) {
    fun start(state: LocalModelsState): LocalProviderStart = factory.start(state.pickerProviderSettings)
}
