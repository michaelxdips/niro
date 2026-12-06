package com.niro.chat.ui.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NiroMotionTest {

    @After
    fun restoreMotion() {
        NiroMotion.reduceMotion = false
    }

    @Test
    fun springsAndNavTransitionsActiveWhenReduceMotionIsOff() {
        NiroMotion.reduceMotion = false
        assertTrue(NiroMotion.spatialFast<Float>() is SpringSpec<Float>)
        assertTrue(NiroMotion.spatialStandard<Float>() is SpringSpec<Float>)
        assertTrue(NiroMotion.spatialExpressive<Float>() is SpringSpec<Float>)
        assertTrue(NiroMotion.effectsStandard<Float>() is TweenSpec<Float>)
        assertTrue(NiroNavTransitions.pushEnter() != EnterTransition.None)
        assertTrue(NiroNavTransitions.popExit() != ExitTransition.None)
        assertEquals(240, NiroMotion.duration(240))
    }

    @Test
    fun reduceMotionCollapsesSpringsToSnapAndTransitionsToNone() {
        NiroMotion.reduceMotion = true
        assertTrue(NiroMotion.spatialFast<Float>() is SnapSpec<Float>)
        assertTrue(NiroMotion.spatialStandard<Float>() is SnapSpec<Float>)
        assertTrue(NiroMotion.spatialExpressive<Float>() is SnapSpec<Float>)
        assertTrue(NiroMotion.effectsStandard<Float>() is SnapSpec<Float>)
        assertTrue(NiroMotion.effectsQuick<Float>() is SnapSpec<Float>)
        assertEquals(EnterTransition.None, NiroNavTransitions.pillarEnter())
        assertEquals(ExitTransition.None, NiroNavTransitions.pillarExit())
        assertEquals(EnterTransition.None, NiroNavTransitions.pushEnter())
        assertEquals(ExitTransition.None, NiroNavTransitions.popExit())
        assertEquals(0, NiroMotion.duration(240))
    }
}
