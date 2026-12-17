package dev.clawd.companion

import android.net.Uri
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
