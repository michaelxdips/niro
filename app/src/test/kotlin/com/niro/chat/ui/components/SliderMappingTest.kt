package com.niro.chat.ui.components

import com.niro.chat.ui.theme.FlagshipSplitPane
import com.niro.chat.ui.theme.clampAndSnapSplitRatio
import org.junit.Assert.assertEquals
import org.junit.Test

class SliderMappingTest {

    @Test
    fun temperatureSliderSnapsToPointZeroFiveStepsWithinBounds() {
        assertEquals(0.0, GenerationSliderModel.snapTemperature(-0.5f), 0.0001)
        assertEquals(0.2, GenerationSliderModel.snapTemperature(0.21f), 0.0001)
        assertEquals(0.7, GenerationSliderModel.snapTemperature(0.72f), 0.0001)
        assertEquals(0.75, GenerationSliderModel.snapTemperature(0.73f), 0.0001)
        assertEquals(2.0, GenerationSliderModel.snapTemperature(3.5f), 0.0001)
        assertEquals("0.70", GenerationSliderModel.formatTemperature(0.7))
    }

    @Test
    fun tokenSliderMapsStopsAndFormatsCleanly() {
        assertEquals(0, GenerationSliderModel.indexForMaxTokens(512))
        assertEquals(3, GenerationSliderModel.indexForMaxTokens(4000))
        assertEquals(8, GenerationSliderModel.indexForMaxTokens(500_000))
        assertEquals(4096, GenerationSliderModel.maxTokensForIndex(3))
        assertEquals(131072, GenerationSliderModel.maxTokensForIndex(99))
        assertEquals("512", GenerationSliderModel.formatTokenStep(512))
        assertEquals("4K", GenerationSliderModel.formatTokenStep(4096))
        assertEquals("128K", GenerationSliderModel.formatTokenStep(131072))
    }

    @Test
    fun backupSliderMapsIntervalAndKeepCopiesSafely() {
        assertEquals(0, BackupSliderModel.indexForIntervalHours(1))
        assertEquals(2, BackupSliderModel.indexForIntervalHours(24))
        assertEquals(5, BackupSliderModel.indexForIntervalHours(200))
        assertEquals(24, BackupSliderModel.intervalHoursForIndex(2))
        assertEquals(1, BackupSliderModel.snapKeepCopies(0f))
        assertEquals(7, BackupSliderModel.snapKeepCopies(6.8f))
        assertEquals(20, BackupSliderModel.snapKeepCopies(99f))
    }

    @Test
    fun splitPaneRatioClampsAndSnapsAroundMidpoint() {
        assertEquals(FlagshipSplitPane.minRatio, clampAndSnapSplitRatio(0.1f), 0.0001f)
        assertEquals(FlagshipSplitPane.maxRatio, clampAndSnapSplitRatio(0.95f), 0.0001f)
        assertEquals(FlagshipSplitPane.snapMidpoint, clampAndSnapSplitRatio(0.485f), 0.0001f)
        assertEquals(FlagshipSplitPane.snapMidpoint, clampAndSnapSplitRatio(0.515f), 0.0001f)
        assertEquals(0.62f, clampAndSnapSplitRatio(0.62f), 0.0001f)
    }
}
