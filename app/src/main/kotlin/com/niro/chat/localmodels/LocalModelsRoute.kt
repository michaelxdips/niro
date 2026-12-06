package com.niro.chat.localmodels

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.niro.chat.ui.settings.LocalModelsScreen

/** Call with an activity-owned ViewModel so the operation and picker state survive rotation. */
@Composable
fun LocalModelsRoute(viewModel: LocalModelsViewModel, onUseModel: (String) -> Unit, onBack: () -> Unit) {
    val state by viewModel.state.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        viewModel.onDocumentSelected(uri)
    }
    LocalModelsScreen(
        state = state,
        onToggleEnabled = viewModel::setEnabled,
        onPickModelFile = {
            try {
                picker.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                viewModel.reportPickerUnavailable()
            } catch (_: SecurityException) {
                viewModel.reportPickerUnavailable()
            } catch (_: IllegalStateException) {
                viewModel.reportPickerUnavailable()
            }
        },
        onRemoveModel = viewModel::removeModel,
        onUseModel = onUseModel,
        onBack = onBack,
    )
}
