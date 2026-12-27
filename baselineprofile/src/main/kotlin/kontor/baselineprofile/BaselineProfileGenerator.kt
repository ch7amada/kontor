package kontor.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records the code Kontor needs at start-up and while scrolling, so Android compiles it at install time. Run
 * `./gradlew :app:generateReleaseBaselineProfile` with an emulator or rooted device (see README) after larger UI changes.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startAndBrowse() = rule.collect(packageName = "kontor.android", includeInStartupProfile = true, maxIterations = 6) {
        pressHome()
        startActivityAndWait()
        for (destination in listOf("Umsätze", "Prüfen", "Einstellungen", "Übersicht")) {
            device.wait(Until.findObject(By.text(destination)), TIMEOUT_MILLIS).click()
            device.waitForIdle()
            device.findObject(By.scrollable(true))?.let { list ->
                list.setGestureMargin(device.displayWidth / 5)
                list.fling(Direction.DOWN)
                list.fling(Direction.UP)
            }
        }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 5_000L
    }
}
