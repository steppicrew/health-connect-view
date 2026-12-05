package de.steppicrew.healthconnectview.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The journey the profile is taken from: the dashboard, a few type screens through every span
 * and some steps back, the overview of writers. What a new install runs first is what it most
 * needs compiled.
 *
 * Labels are the English ones; the project emulator runs in English. A label that is not
 * found is skipped rather than failed, so a renamed chip costs coverage, not the build.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() {
        val target = InstrumentationRegistry.getArguments().getString("targetAppId") ?: PACKAGE
        grantHealthPermissions(target)
        rule.collect(packageName = target) {
            pressHome()
            startActivityAndWait()
            device.waitForIdle()
            device.wait(Until.hasObject(By.text("Steps")), LOAD_MS)
            device.findObject(By.scrollable(true))?.let { list ->
                list.scroll(Direction.DOWN, 1f)
                list.scroll(Direction.UP, 1f)
            }
            for (type in listOf("Steps", "Heart rate variability", "Sleep", "Resting heart rate")) {
                openType(device, type)
            }
        }
    }

    private fun openType(device: UiDevice, label: String) {
        val tile = device.findObject(By.text(label)) ?: return
        tile.click()
        device.wait(Until.hasObject(By.text("Day")), LOAD_MS)
        settle(device)
        repeat(3) {
            device.findObject(By.desc("Earlier"))?.click()
            settle(device)
        }
        device.findObject(By.desc("Jump to now"))?.click()
        settle(device)
        for (span in listOf("Week", "4 weeks", "Year", "Day")) {
            device.findObject(By.text(span))?.click() ?: continue
            settle(device)
        }
        device.pressBack()
        device.wait(Until.hasObject(By.text("Steps")), LOAD_MS)
    }

    /** Long enough for a window to load on the emulator, so its drawing is in the profile too. */
    private fun settle(device: UiDevice) {
        device.waitForIdle()
        Thread.sleep(STEP_MS)
    }

    /**
     * Every Health Connect read permission the app asks for, granted from the shell: the
     * generator cannot tap Health Connect's own dialog. Runtime permissions since Android 14.
     */
    private fun grantHealthPermissions(target: String) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val dump = device.executeShellCommand("dumpsys package $target")
        Regex("""android\.permission\.health\.READ_[A-Z_]+""").findAll(dump).map { it.value }.toSet()
            .forEach { device.executeShellCommand("pm grant $target $it") }
    }

    private companion object {
        const val PACKAGE = "de.steppicrew.healthconnectview"
        const val LOAD_MS = 30_000L
        const val STEP_MS = 3_000L
    }
}
