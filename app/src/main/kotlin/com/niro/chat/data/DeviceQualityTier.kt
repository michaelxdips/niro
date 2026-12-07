package com.niro.chat.data

enum class ThermalStateLevel {
    NONE,
    MODERATE,
    SEVERE,
}

enum class QualityTier {
    HIGH,
    BALANCED,
    CONSERVATIVE,
}

data class DeviceTelemetrySnapshot(
    val availableRamMb: Long,
    val lowMemoryFlag: Boolean,
    val batterySaverEnabled: Boolean,
    val thermalState: ThermalStateLevel,
    val isMeteredNetwork: Boolean,
)

data class QualityTierProfile(
    val tier: QualityTier,
    val maxImageDimensionPx: Int,
    val maxConcurrentJobs: Int,
    val maxStreamingBatchSize: Int,
    val transitionNotice: String?,
)

/**
 * Adaptive device quality-tier policy for mid-range vs flagship phones (`GAP-068`).
 */
object AdaptiveQualityTierResolver {

    fun resolve(
        snapshot: DeviceTelemetrySnapshot,
        previousTier: QualityTier? = null,
    ): QualityTierProfile {
        val tier = when {
            snapshot.lowMemoryFlag || snapshot.thermalState == ThermalStateLevel.SEVERE || snapshot.availableRamMb < 1024L ->
                QualityTier.CONSERVATIVE
            snapshot.batterySaverEnabled || snapshot.thermalState == ThermalStateLevel.MODERATE || snapshot.availableRamMb < 2560L ->
                QualityTier.BALANCED
            else -> QualityTier.HIGH
        }

        val notice = if (previousTier != null && previousTier != tier) {
            "Adjusted device quality tier from ${previousTier.name} to ${tier.name} based on memory/thermal headroom."
        } else {
            null
        }

        return when (tier) {
            QualityTier.HIGH -> QualityTierProfile(
                tier = QualityTier.HIGH,
                maxImageDimensionPx = 2048,
                maxConcurrentJobs = 4,
                maxStreamingBatchSize = 8,
                transitionNotice = notice,
            )
            QualityTier.BALANCED -> QualityTierProfile(
                tier = QualityTier.BALANCED,
                maxImageDimensionPx = 1280,
                maxConcurrentJobs = 2,
                maxStreamingBatchSize = 4,
                transitionNotice = notice,
            )
            QualityTier.CONSERVATIVE -> QualityTierProfile(
                tier = QualityTier.CONSERVATIVE,
                maxImageDimensionPx = 768,
                maxConcurrentJobs = 1,
                maxStreamingBatchSize = 2,
                transitionNotice = notice,
            )
        }
    }
}
