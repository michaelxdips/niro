package com.niro.provider.local

/** One imported GGUF file as recorded after a successful import. */
data class LocalModel(
    val id: String,
    val displayName: String,
    val path: String,
    val contextLength: Int,
    val architecture: String?,
)

/**
 * Local inference settings. [enabled] defaults to false: the provider factory reads this before it
 * touches the native loader, so a fresh install cannot load the library or show a local model.
 */
data class LocalModelSettings(
    val enabled: Boolean = false,
    val models: List<LocalModel> = emptyList(),
    val threadCount: Int = 4,
) {
    /** What the model picker may list. Empty while the feature is off, imported files or not. */
    fun pickerModels(): List<LocalModel> = if (enabled) models else emptyList()
}
