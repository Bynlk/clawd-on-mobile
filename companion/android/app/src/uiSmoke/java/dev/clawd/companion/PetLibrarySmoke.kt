package dev.clawd.companion

import android.graphics.Bitmap
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PetLibrarySmoke {
    @Test fun unusableCacheFallsBackToClawdWithoutChangingSelection() {
        val app = RuntimeEnvironment.getApplication()
        val folder = java.io.File(app.noBackupFilesDir, "pets").apply { mkdirs() }
        val file = java.io.File(folder, "${java.util.UUID.randomUUID()}.png")
        val prefs = app.getSharedPreferences("pets", 0)
        val old = prefs.getString("selected", null)
        prefs.edit().putString("selected", file.name).apply()
        try {
            for (legacy in listOf(false, true)) {
                val expected = loadPetFrame(app, "Clawd", 56, legacy)
                assertTrue(expected.image.sameAs(loadPetFrame(app, file.name, 56, legacy).image))
                file.writeText("corrupt fixture")
                assertNull(readCachedPet(app, file.name))
                val fallback = loadPetFrame(app, file.name, 56, legacy)
                assertTrue(expected.image.sameAs(fallback.image))
                assertEquals(expected.tiles, fallback.tiles)
                assertTrue(file.delete())
            }
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            assertNull(readCachedPet(app, file.name))
            bitmap.eraseColor(0xFFFF0000.toInt())
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val custom = requireNotNull(readCachedPet(app, file.name))
            assertTrue(bitmap.sameAs(custom))
            assertEquals(file.name, prefs.getString("selected", null))
        } finally {
            file.delete()
            prefs.edit().putString("selected", old).apply()
        }
    }

    @Test fun sizeAndSelectionAreVisibleImmediatelyToTheService() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("pets", 0)
        val pets = PetLibrary(app, this)
        val original = pets.size
        try {
            pets.move(1)
            assertEquals(pets.selected, prefs.getString("selected", null))
            pets.resize(140)
            assertEquals(128, prefs.getInt("size", 0))
            pets.resize(24)
            assertEquals(32, prefs.getInt("size", 0))
            pets.resize(78)
            assertEquals(78, PetLibrary(app, this).size)
        } finally {
            pets.resize(original)
            pets.move(-1)
        }
    }

    @Test fun transparentImportLeavesCurrentPetAndFilesUntouched() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val pets = PetLibrary(app, this)
        val resolver = shadowOf(app.contentResolver)
        val prefs = app.getSharedPreferences("pets", 0)
        val folder = java.io.File(app.noBackupFilesDir, "pets")
        val files = folder.list().orEmpty().toSet()
        val names = pets.names
        val selected = pets.selected
        val saved = prefs.getString("selected", null)
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        fun register(name: String): Uri {
            val uri = Uri.parse("content://test/$name.png")
            val bytes = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            resolver.registerInputStream(uri, bytes.toByteArray().inputStream())
            return uri
        }
        try {
            bitmap.eraseColor(0)
            assertFalse(pets.add(register("empty")))
            assertFalse(pets.busy)
            assertEquals(selected, pets.selected)
            assertEquals(saved, prefs.getString("selected", null))
            assertEquals(names, pets.names)
            assertEquals(files, folder.list().orEmpty().toSet())
            bitmap.setPixel(7, 8, 0x80FF0000.toInt())
            assertTrue(pets.add(register("visible")))
            assertTrue(pets.custom)
            assertEquals(pets.selected, prefs.getString("selected", null))
        } finally {
            bitmap.recycle()
            if (pets.selected != selected && pets.custom) pets.remove()
        }
    }

    @Test fun importPersistsWithoutTheOriginalAndRemovalKeepsBuiltins() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val uri = Uri.parse("content://test/pet.png")
        val resolver = shadowOf(app.contentResolver)
        val original = app.resources.openRawResource(R.drawable.pet_calico).use { it.readBytes() }
        resolver.registerInputStream(uri, original.inputStream())
        val pets = PetLibrary(app, this)
        val before = pets.names
        try {
            assertTrue(pets.add(uri))
            assertEquals(pets.selected, app.getSharedPreferences("pets", 0).getString("selected", null))
            val restored = PetLibrary(app, this)
            assertTrue(restored.custom)
            assertEquals(pets.selected, restored.selected)
            val image = requireNotNull(restored.read(restored.selected))
            assertTrue(image.width in 1..768 && image.height in 1..768)
            assertTrue(restored.remove())
            assertEquals(before, PetLibrary(app, this).names)
            assertFalse(restored.remove())
            resolver.registerInputStream(uri, byteArrayOf(0, 1, 2).inputStream())
            assertFalse(restored.add(uri))
            assertFalse(restored.add(Uri.parse("file:///private.jpg")))
            assertEquals(before, restored.names)
        } finally {
            if (pets.custom) pets.remove()
        }
    }
}
