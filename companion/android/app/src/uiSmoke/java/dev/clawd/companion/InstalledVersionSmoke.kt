package dev.clawd.companion

import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.lifecycle.lifecycleScope
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
class InstalledVersionSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    @Test fun aboutAtEndOfTheProductionPreferencesPage() {
        val activity = compose.activity
        val version = checkNotNull(installedVersion(activity))
        val prefs = Preferences(activity)
        val pets = PetLibrary(activity.application, activity.lifecycleScope)
        val lan = LanController(activity.application, activity.lifecycleScope,
            loadPeers = { emptyList() }, receiptLedger = ReceiptLedger(TestReceipts()))
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalPetLibrary provides pets,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                ) { MaterialTheme { BranchApp(prefs, lan) } }
            }
            compose.onNodeWithTag("tab-Me").performClick().assertIsSelected()
            val card = compose.onNodeWithTag("installed-version").performScrollTo().assertIsDisplayed()
            assertField("name", version.name)
            assertField("code", version.code.toString())
            assertField("debug", activity.getString(if (version.debuggable)
                R.string.installed_version_debug_on else R.string.installed_version_debug_off))
            assertTrue("The about card must be above the bottom navigation",
                card.getUnclippedBoundsInRoot().bottom <= compose.onNodeWithTag("tab-Me").getUnclippedBoundsInRoot().top)
            capture("01")
            compose.onNodeWithTag("tab-Sessions").assertIsDisplayed().performClick().assertIsSelected()
        } finally {
            compose.runOnIdle { lan.stop() }
        }
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h680dp-port-mdpi")
    fun syntheticMetadataAndUnavailableCardsAtDoubleFontScale() {
        val version = mutableStateOf<InstalledVersion?>(InstalledVersion("0.44-test", 4_294_967_297L, false))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                MaterialTheme { InstalledVersionCard(version.value) }
            }
        }
        assertField("name", "0.44-test")
        assertField("code", "4294967297")
        assertField("debug", compose.activity.getString(R.string.installed_version_debug_off))
        capture("02")
        compose.runOnIdle { version.value = null }
        assertField("unavailable", compose.activity.getString(R.string.installed_version_unavailable))
        listOf("name", "code", "debug").forEach { compose.onNodeWithTag("installed-version-$it").assertDoesNotExist() }
        capture("03")
    }

    private fun assertField(field: String, value: String) =
        compose.onNodeWithTag("installed-version-$field", useUnmergedTree = true).assertTextEquals(value).assertIsDisplayed()

    private fun capture(name: String) {
        if (System.getenv("CLAWD_INSTALLED_VERSION_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-44")
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
class InstalledVersionPackageSmoke {
    @Suppress("DEPRECATION")
    @Test @Config(sdk = [23])
    fun legacyPackageInfoReturnsOwnVersionAndDebugFlag() {
        val app = RuntimeEnvironment.getApplication()
        val metadata = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName)
        val applicationInfo = checkNotNull(metadata.applicationInfo)
        val (name, code, flags) = Triple(metadata.versionName, metadata.versionCode, applicationInfo.flags)
        try {
            metadata.versionName = "0.44-legacy"
            metadata.versionCode = 437
            applicationInfo.flags = flags or ApplicationInfo.FLAG_DEBUGGABLE
            assertEquals(InstalledVersion("0.44-legacy", 437, true), installedVersion(app))
        } finally {
            metadata.versionName = name
            metadata.versionCode = code
            applicationInfo.flags = flags
        }
    }

    @Test @Config(sdk = [35])
    fun modernPackageInfoKeepsLongBuildNumberAndHandlesUnavailableMetadata() {
        val app = RuntimeEnvironment.getApplication()
        val metadata = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName)
        val applicationInfo = checkNotNull(metadata.applicationInfo)
        val (name, code, flags) = Triple(metadata.versionName, metadata.longVersionCode, applicationInfo.flags)
        try {
            metadata.versionName = "0.44-modern"
            metadata.setLongVersionCode(4_294_967_297L)
            applicationInfo.flags = flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
            assertEquals(InstalledVersion("0.44-modern", 4_294_967_297L, false), installedVersion(app))
            metadata.versionName = null
            assertNull(installedVersion(app))
            val missing = object : ContextWrapper(app) {
                override fun getPackageName() = "dev.clawd.companion.missing.fixture"
            }
            assertNull(installedVersion(missing))
        } finally {
            metadata.versionName = name
            metadata.setLongVersionCode(code)
            applicationInfo.flags = flags
        }
    }
}
