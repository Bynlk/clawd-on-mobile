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
class DemoCaptureSmoke {
    companion object {
        @BeforeClass @JvmStatic fun requireOptIn() {
            org.junit.Assume.assumeTrue(System.getenv("CLAWD_CAPTURE_ANDROID") == "1")
        }
    }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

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

    private fun enter() {
        compose.onNodeWithText("体验本地演示").performScrollTo().performClick()
        compose.onNodeWithText("未连接任何电脑", substring = true).assertIsDisplayed()
    }

    @Test fun phone() {
        capture("android-offline")
        enter()
        capture("android-sessions")
        compose.onNodeWithTag("chat-filter").performClick()
        compose.onNodeWithContentDescription("同步平板端导航", substring = true).performScrollTo().performClick()
        compose.onNodeWithTag("chat-input").performScrollTo().performTextInput("查看平板导航的进度")
        compose.onNodeWithTag("chat-lose").performScrollTo().performClick()
        compose.onNodeWithTag("chat-recover").performScrollTo().assertIsDisplayed()
        capture("android-chat-unknown")
        compose.onNodeWithTag("chat-recover").performClick()
        compose.onNodeWithTag("chat-reply").performScrollTo().assertIsDisplayed()
        capture("android-chat-reply")
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w960dp-h740dp-land-night-mdpi")
    fun tablet() {
        enter()
        compose.onNodeWithContentDescription("清理构建缓存脚本", substring = true).performClick()
        compose.onNodeWithText("涉及删除操作", substring = true).assertIsDisplayed()
        capture("android-tablet")
    }
}
