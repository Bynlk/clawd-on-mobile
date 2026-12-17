package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstalledVersionTest {
    @Test fun preservesActualVersionAndLongCodeIndependentlyOfDebugFlag() {
        for (debug in listOf(false, true)) {
            val version = InstalledVersion("0.1.0-dev", 4_294_967_297L, debug)
            assertEquals(version, readInstalledVersion { version })
        }
    }

    @Test fun missingMetadataDoesNotInventAnInstalledVersion() {
        assertNull(readInstalledVersion { InstalledVersion("  ", 1, true) })
        assertNull(readInstalledVersion { InstalledVersion("0.1", -1, false) })
        assertNull(readInstalledVersion { error("No metadata") })
    }

    @Test fun deniedPackageLookupDoesNotLeakAnError() {
        assertNull(readInstalledVersion { throw SecurityException("unavailable") })
    }
}
