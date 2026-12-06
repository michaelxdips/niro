package com.niro.chat.smoke

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.niro.chat.MainActivity
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The shell smoke test: the real `MainActivity` and its real dependencies (database, settings,
 * credential store) start on the device without a crash, and survive a configuration change.
 *
 * This deliberately asserts no visual detail. It answers one question that JVM tests cannot: the
 * composition root wires every module on this device without throwing, and the launch path stays up
 * long enough to resume.
 */
@RunWith(AndroidJUnit4::class)
class ShellNavigationSmokeDeviceTest {

    @Test
    fun theAppStartsAndStaysUp() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.onActivity { activity ->
                assertFalse("MainActivity finished during launch", activity.isFinishing)
                assertFalse("MainActivity was destroyed during launch", activity.isDestroyed)
            }
        }
    }

    @Test
    fun theAppSurvivesARecreate() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.recreate()
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.onActivity { activity ->
                assertFalse("MainActivity finished after recreate", activity.isFinishing)
            }
        }
    }
}
