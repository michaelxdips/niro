package com.niro.provider.local

/** Outcome of asking for the local provider. The missing-library case is explicit, not silent. */
sealed interface LocalProviderStart {
    /** Settings switch is off: no provider was built and no library was loaded. */
    data object Disabled : LocalProviderStart

    /** Switch is on, but this build has no libniro_llama.so. */
    data object NativeRuntimeMissing : LocalProviderStart

    data class Ready(val provider: LocalGgufProvider) : LocalProviderStart
}

/**
 * Composition point for local inference. The settings check comes first, so an off switch means zero
 * library loads, zero native calls, and zero provider instances.
 */
class LocalProviderFactory(
    private val loader: NativeLibraryLoader = SystemNativeLibraryLoader,
    private val bridge: LlamaBridgeApi = JniLlamaBridge,
    private val runnerFactory: (LlamaBridgeApi) -> ModelRunner = { BridgeModelRunner(it) },
) {
    fun start(settings: LocalModelSettings): LocalProviderStart {
        if (!settings.enabled) return LocalProviderStart.Disabled
        if (!loader.load()) return LocalProviderStart.NativeRuntimeMissing
        return LocalProviderStart.Ready(
            LocalGgufProvider(settings, bridge, LocalModelLifecycle(runnerFactory(bridge))),
        )
    }
}
