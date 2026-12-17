package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupOrderTest {
    private val first = SessionRow("bc", "a", "Desk", "Codex", "lib", "Build", 1, chatEpoch = "1".repeat(32))
    private val twin = first.copy(deviceId = "ab", updatedAtMillis = 2, chatEpoch = "2".repeat(32))
    private val alert = twin.copy(id = "c", activity = "attention", updatedAtMillis = 3)
    private val otherAgent = first.copy(id = "d", agent = "Claude", activity = "interrupted")
    private val otherProject = first.copy(id = "e", project = "app", updatedAtMillis = 9)
    private val rows = listOf(first, twin, alert, otherAgent, otherProject)

    // Indices into device, agent, project. Check every depth independently of production keys.
    private val orders = mapOf(
        GroupOrder.DeviceAgentProject to listOf(0, 1, 2),
        GroupOrder.DeviceProjectAgent to listOf(0, 2, 1),
        GroupOrder.AgentDeviceProject to listOf(1, 0, 2),
        GroupOrder.AgentProjectDevice to listOf(1, 2, 0),
        GroupOrder.ProjectDeviceAgent to listOf(2, 0, 1),
        GroupOrder.ProjectAgentDevice to listOf(2, 1, 0),
    )

    private fun leaves(groups: List<BrowserGroup>): List<SessionRow> = groups.flatMap {
        if (it.children.isEmpty()) it.rows else leaves(it.children)
    }

    @Test fun allOrdersKeepExactTargetsAndDeviceLabelsAtEveryDepth() {
        assertEquals(GroupOrder.values().toSet(), orders.keys)
        assertEquals(sessionGroups(rows), sessionGroups(rows, order = GroupOrder.DeviceAgentProject))
        assertEquals(rows.size, rows.map { it.stableKey }.toSet().size)
        for ((order, levels) in orders) {
            val roots = sessionGroups(rows, order = order)
            assertEquals(rows.size, leaves(roots).size)
            for (row in rows) {
                val keys = listOf(row.deviceId, row.agent, row.project)
                val labels = listOf(row.device, row.agent, row.project)
                var children = roots
                var path = emptyList<String>()
                for (level in levels) {
                    path = path + keys[level]
                    val group = children.single { it.path == path }
                    assertEquals(labels[level], group.label)
                    assertSame(row, group.rows.single { it.stableKey == row.stableKey })
                    children = group.children
                }
                assertTrue(children.isEmpty())
            }
        }
    }

    @Test fun projectFirstAggregatesNamesButDeviceLeavesStaySeparate() {
        val groups = sessionGroups(rows, order = GroupOrder.ProjectAgentDevice)
        assertEquals(listOf("lib", "app"), groups.map { it.label })
        val library = groups.first()
        assertEquals(4, library.rows.size)
        val devices = library.children.single { it.label == "Codex" }.children
        assertEquals(listOf("Desk", "Desk"), devices.map { it.label })
        assertEquals(listOf(listOf(first), listOf(twin, alert)), devices.map { it.rows })
    }

    @Test fun searchAttentionAndRemovalRebuildOnlyMatchingBranches() {
        for (order in orders.keys) {
            val filtered = matchingSessions(rows, " LIB ", attentionOnly = true)
            val groups = sessionGroups(filtered, order = order)
            assertEquals(2, groups.sumOf { it.rows.size })
            assertEquals(setOf(alert, otherAgent), leaves(groups).toSet())
            val remaining = rows.filterNot { it.deviceId == twin.deviceId }
            val afterRemoval = sessionGroups(matchingSessions(remaining, "codex"), order = order)
            assertEquals(listOf(otherProject, first), leaves(afterRemoval))
            assertTrue(sessionGroups(matchingSessions(rows, "missing"), order = order).isEmpty())
        }
    }

    @Test fun delimitersCannotMergeDifferentPaths() {
        val a = first.copy(agent = "x:y", project = "z")
        val b = first.copy(id = "2", agent = "x", project = "y:z")
        val c = first.copy(id = "3", agent = "y:z", project = "x")
        val d = first.copy(id = "4", agent = "z", project = "x:y")
        for (order in orders.keys) {
            val paths = sessionGroups(listOf(a, b, c, d), order = order)
                .flatMap { it.children }.flatMap { it.children }.map { it.path }
            assertEquals(4, paths.toSet().size)
        }
    }
}
