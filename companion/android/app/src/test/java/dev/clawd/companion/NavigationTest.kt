package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavigationTest {
    @Test fun launchOnWorkspaceAndDelegateRootBackToAndroid() {
        assertEquals(Page.Workspace, Navigation().page)
        assertNull(Navigation().back())
    }

    @Test fun deviceShortcutReturnsToCallerEvenAfterRestoreAndRepeatedTap() {
        val browse = Navigation().select(Page.Browse)
        val devices = browse.openDevices().openDevices().select(Page.Devices)
        val restored = Navigation.restore(devices.page.name, devices.returnTo.name)
        assertEquals(Page.Devices, restored.page)
        assertEquals(browse, restored.back())
        assertEquals(Navigation(), restored.back()?.back())
    }

    @Test fun selectingDevicesFromTheTabBarGoesBackToWorkspace() {
        assertEquals(Navigation(), Navigation().select(Page.Browse).select(Page.Devices).back())
        assertEquals(Navigation(), Navigation().openDevices().back())
    }

    @Test fun corruptSavedRoutesCannotTrapBackNavigation() {
        assertEquals(Navigation(), Navigation.restore("missing", "Browse"))
        assertEquals(Navigation(), Navigation.restore(null, null))
        assertEquals(Navigation(), Navigation.restore("Devices", "Devices").back())
    }
}
