package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Optional native rendering of the actual activity. Never synthesize missing pixels. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class BranchCaptureSmoke {
    companion object {
        @BeforeClass @JvmStatic fun requireOptIn() {
            org.junit.Assume.assumeTrue(System.getenv("CLAWD_CAPTURE_ANDROID") == "1")
        }
    }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @org.junit.After fun clearPreferences() {
        listOf("appearance", "pets").forEach {
            compose.activity.getSharedPreferences(it, 0).edit().clear().commit()
        }
    }

    private fun capture(name: String) {
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/android/screenshots")
        check(directory.mkdirs() || directory.isDirectory)
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                view.draw(Canvas(it))
            }
        }
        try {
            val colors = mutableSetOf<Int>()
            for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) {
                colors.add(bitmap.getPixel(x, y))
            }
            check(colors.size > 32) { "Refusing blank or incomplete Android frame" }
            File(directory, "$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun incompatiblePreferencesFallBackWithoutLosingValidChoices() {
        val activity = compose.activity
        activity.getSharedPreferences("appearance", 0).edit()
            .putInt("theme", 1).putString("language", "retired")
            .putString("mode", "Recent").putInt("steps", 2).commit()
        val prefs = Preferences(activity)
        check(prefs.theme == ThemeMode.System && prefs.language == Language.System)
        check(prefs.mode == BrowseMode.Recent && !prefs.steps)
    }

    @Test fun phone() {
        compose.onNodeWithText("体验本地演示").assertDoesNotExist()
        compose.onNodeWithText("查看设备").assertExists()
        compose.onNodeWithContentDescription("Clawd").assertDoesNotExist()
        capture("branch-home")
        compose.onNodeWithTag("tab-Devices").performClick()
        compose.onNodeWithText("尚未配对电脑").assertIsDisplayed()
        capture("branch-devices")
        compose.onNodeWithTag("tab-Me").performClick()
        compose.onNodeWithContentDescription("下一个桌宠").performClick()
        compose.onNodeWithText("Calico").assertIsDisplayed()
        compose.onNodeWithText("开启系统桌宠").assertIsDisplayed()
        capture("branch-me")
        compose.onNodeWithContentDescription("上一个桌宠").performClick()
        compose.onNodeWithTag("choice-theme").performScrollTo().performClick()
        compose.onNodeWithText("深色").performClick()
        capture("branch-dark")
        compose.onNodeWithTag("choice-language").performScrollTo().performClick()
        compose.onNodeWithText("English").performClick()
        compose.onNodeWithText("Language").assertExists()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("Language").assertExists()
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h568dp-port-mdpi")
    fun smallPhone() {
        compose.onNodeWithTag("tab-Me").performClick()
        capture("branch-small")
        compose.onNodeWithContentDescription("桌宠设置").performClick()
        compose.onNodeWithText("显示大小滑杆").assertExists()
    }
}
