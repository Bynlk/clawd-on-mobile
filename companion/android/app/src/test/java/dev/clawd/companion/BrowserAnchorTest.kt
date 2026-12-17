package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BrowserAnchorTest {
    private val first = SessionRow("bc", "a", "Desk", "Codex", "Atlas", "Review", 1)
    private val twin = first.copy(deviceId = "ab")
    private val order = GroupOrder.ProjectAgentDevice
    private val path = listOf("Atlas", "Codex", "a")
    private val start = BrowserPosition(0, 0)

    @Test fun recentFollowsDeviceAndSessionThroughReorderAndMetadataChanges() {
        val anchor = BrowserAnchor(BrowserKeys.recent(first), 37)
        val updated = first.copy(device = "#1 · Desk", title = "Edited", updatedAtMillis = 5)
        val keys = listOf("banner", BrowserKeys.recent(twin), BrowserKeys.recent(updated))
        assertEquals(BrowserPosition(2, 37), resolveBrowserAnchor(anchor, keys))
        assertEquals(BrowserPosition(0, 37), resolveBrowserAnchor(anchor, keys.reversed()))
        assertNotEquals(anchor.key, BrowserKeys.recent(twin.copy(id = "c")))
    }

    @Test fun removedAmbiguousOrMissingTargetNeverRestoresOldOffset() {
        val key = BrowserKeys.recent(first)
        val anchor = BrowserAnchor(key, 70)
        assertEquals(start, resolveBrowserAnchor(null, listOf(key)))
        assertEquals(start, resolveBrowserAnchor(anchor, emptyList()))
        assertEquals(start, resolveBrowserAnchor(anchor, listOf("banner", BrowserKeys.recent(twin))))
        assertEquals(start, resolveBrowserAnchor(anchor, listOf("banner", key, key)))
        assertEquals(BrowserPosition(1, 0), resolveBrowserAnchor(anchor.copy(offset = -1), listOf("banner", key)))
    }

    @Test fun groupedLeafIsDistinctFromRecentHeaderAndSameNamedMachine() {
        val key = BrowserKeys.leaf(order, path, first)
        val anchor = BrowserAnchor(key, 11)
        val headers = listOf(BrowserKeys.recent(first), BrowserKeys.group(order, path))
        assertEquals(start, resolveBrowserAnchor(anchor, headers))
        assertEquals(BrowserPosition(2, 11), resolveBrowserAnchor(anchor, headers + key))
        assertNotEquals(key, BrowserKeys.leaf(order, path, twin))
        assertNotEquals(key, BrowserKeys.leaf(order, path.dropLast(1), first))
    }

    @Test fun ordersAndDelimiterContainingSegmentsCannotShareAnAnchor() {
        val paths = listOf(listOf("a:b", "c"), listOf("a", "b:c"), listOf("", "a:b:c"), listOf("a:b:c", ""))
        val keys = GroupOrder.values().flatMap { current ->
            paths.flatMap { p -> listOf(BrowserKeys.group(current, p), BrowserKeys.leaf(current, p, first)) }
        }
        assertEquals(6 * paths.size * 2, keys.toSet().size)
    }

    @Test fun drillDownReturnsOnlyToAnExistingAncestorNeverASibling() {
        val available = setOf(path.take(1), path.take(2), path.take(2) + "ab")
        assertEquals(path, validBrowserPath(path, available + setOf(path)))
        assertEquals(path.take(2), validBrowserPath(path, available))
        assertEquals(path.take(1), validBrowserPath(path, setOf(path.take(1))))
        assertEquals(emptyList<String>(), validBrowserPath(path, setOf(listOf("Other"))))
        assertEquals(emptyList<String>(), validBrowserPath(emptyList(), available))
    }
}
