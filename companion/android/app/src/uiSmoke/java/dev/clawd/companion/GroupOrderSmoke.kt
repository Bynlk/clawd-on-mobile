package dev.clawd.companion

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.lifecycleScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class GroupOrderSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    // Even the LAN address and per-machine session ID collide.
    private val session = LanSession("same", "Codex", "Atlas", "Review", 20)
    private val first = LanDevice("a", "Desk", "192.168.1.2", LanStatus.Online, true, listOf(session))
    private val second = first.copy(id = "b", sessions = listOf(session.copy(updatedAtMillis = 10)))
    private val devices = mutableStateOf(listOf(first, second))
    private val opened = mutableListOf<Pair<String, String>>()

    @After fun clearPreferences() {
        compose.activity.getSharedPreferences("appearance", 0).edit().clear().commit()
    }

    @Test fun systemAppearanceResetPreservesOtherPreferences() {
        val prefs = Preferences(compose.activity).apply {
            chooseTheme(ThemeMode.Oled)
            chooseLanguage(Language.English)
            chooseMode(BrowseMode.Both)
            chooseGroupOrder(GroupOrder.AgentDeviceProject)
            chooseSteps(true)
            chooseForegroundNotices(true)
            chooseSessionDensity(SessionDensity.Compact)
        }
        val activity = compose.activity
        val pets = PetLibrary(activity.application, activity.lifecycleScope)
        compose.setContent {
            CompositionLocalProvider(LocalPetLibrary provides pets) {
                MaterialTheme { PreferencesPage(prefs) }
            }
        }
        val reset = compose.onNodeWithTag("reset-appearance")
        reset.performScrollTo().assertIsEnabled().performClick().assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(ThemeMode.System, prefs.theme)
            assertEquals(Language.System, prefs.language)
            val reloaded = Preferences(compose.activity)
            assertEquals(ThemeMode.System, reloaded.theme)
            assertEquals(Language.System, reloaded.language)
            assertEquals(BrowseMode.Both, reloaded.mode)
            assertEquals(GroupOrder.AgentDeviceProject, reloaded.groupOrder)
            assertEquals(true, reloaded.steps)
            assertEquals(true, reloaded.foregroundNotices)
            assertEquals(SessionDensity.Compact, reloaded.sessionDensity)
        }
    }

    @Test fun choosingCompactSpacingPersistsTheExplicitSelection() {
        val activity = compose.activity
        val prefs = Preferences(activity)
        val pets = PetLibrary(activity.application, activity.lifecycleScope)
        compose.setContent {
            CompositionLocalProvider(LocalPetLibrary provides pets) {
                MaterialTheme { PreferencesPage(prefs) }
            }
        }
        val picker = compose.onNodeWithTag("choice-session-density")
        picker.performScrollTo().assertTextContains("标准").performClick()
        compose.onNodeWithText("紧凑").performClick()
        picker.assertTextContains("紧凑")
        compose.runOnIdle {
            assertEquals(SessionDensity.Compact, Preferences(activity).sessionDensity)
        }
        compose.onNodeWithTag("choice-browse-tree").performScrollTo().performClick()
        compose.onNodeWithText("逐级").performClick()
        compose.onNodeWithTag("choice-browse-mode").performScrollTo().performClick()
        compose.onNodeWithText(activity.getString(R.string.browser_both)).performClick()
        compose.runOnIdle {
            prefs.chooseTheme(ThemeMode.Oled)
            prefs.chooseForegroundNotices(true)
            prefs.chooseGroupOrder(GroupOrder.AgentProjectDevice)
            assertEquals(BrowseMode.Both, Preferences(activity).mode)
            assertEquals(true, Preferences(activity).steps)
        }
        compose.onNodeWithTag("reset-browsing").performScrollTo().performClick().assertIsNotEnabled()
        compose.runOnIdle {
            val restored = Preferences(activity)
            assertEquals(false, restored.hasCustomBrowsing)
            assertEquals(ThemeMode.Oled, restored.theme)
            assertEquals(true, restored.foregroundNotices)
        }
    }

    @Test fun deepNavigationCanJumpStraightToTheFirstLevel() {
        show(GroupOrder.ProjectAgentDevice, steps = true)
        group("Atlas", 2).performClick()
        group("Codex", 2).performClick()
        compose.onNodeWithTag("browse-root").performClick()
        group("Atlas", 2).assertIsDisplayed()
        compose.onNodeWithTag("browse-root").assertDoesNotExist()
        assertEquals(0, opened.size)
    }

    private fun show(order: GroupOrder, steps: Boolean = false) {
        val prefs = Preferences(compose.activity).apply {
            chooseMode(BrowseMode.Projects)
            chooseSteps(steps)
            chooseGroupOrder(order)
        }
        compose.setContent {
            MaterialTheme {
                val snapshot = devices.value
                SessionBrowser(SessionFeed(visibleSessions(snapshot), emptySessionHint(snapshot)) {
                    opened.add(it.deviceId to it.id)
                }, prefs) {}
            }
        }
    }

    private fun select(order: GroupOrder) {
        compose.onNodeWithTag("group-order-picker").assertIsDisplayed().performClick()
        compose.onNodeWithTag("group-order-${order.name}").performScrollTo().performClick()
    }

    private fun group(label: String, count: Int) =
        compose.onNode(hasText(label) and hasText(count.toString()) and hasClickAction())

    private fun leafMatcher(device: String) =
        hasText("Review") and hasText("$device · Codex · Atlas") and hasClickAction()

    private fun leaf(device: String) = compose.onNode(leafMatcher(device))

    private fun clickInBrowser(target: SemanticsMatcher) {
        compose.onNodeWithTag("session-browser-list").performScrollToNode(target)
        compose.onNode(target).performClick()
    }

    private fun clickGroup(label: String, count: Int) =
        clickInBrowser(hasText(label) and hasText(count.toString()) and hasClickAction())

    private fun assertPicker(label: String) {
        compose.onAllNodesWithTag("group-order-picker").assertCountEquals(1)
        compose.onNodeWithTag("group-order-picker").assertIsDisplayed().assert(hasText(label))
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h568dp-port-mdpi")
    fun unpairedAndConnectedEmptyPagesAllowChoosingBeforeAnySessionArrives() {
        devices.value = emptyList()
        show(GroupOrder.DeviceAgentProject)
        assertPicker("电脑 → Agent → 项目")
        compose.onNodeWithText(compose.activity.getString(R.string.browser_unpaired)).assertExists()
        compose.onNodeWithText("查看设备").assertExists()
        select(GroupOrder.ProjectDeviceAgent)
        compose.onNodeWithText("组合").performClick()
        assertPicker("项目 → 电脑 → Agent")
        select(GroupOrder.AgentProjectDevice)
        compose.runOnIdle { devices.value = listOf(first.copy(sessions = emptyList())) }
        compose.onNodeWithText(compose.activity.getString(R.string.browser_no_active)).assertExists()
        assertPicker("Agent → 项目 → 电脑")
        compose.onNodeWithText("项目").performClick()
        assertPicker("Agent → 项目 → 电脑")
        select(GroupOrder.AgentDeviceProject)
        compose.onNodeWithText("最近").performClick()
        compose.onNodeWithTag("group-order-picker").assertDoesNotExist()
        compose.onNodeWithText("查看设备").assertExists()
        assertEquals(GroupOrder.AgentDeviceProject, Preferences(compose.activity).groupOrder)
    }

    @Test fun firstPairedSessionsUseTheAgentOrderChosenBeforePairing() {
        devices.value = emptyList()
        show(GroupOrder.DeviceAgentProject, steps = true)
        select(GroupOrder.AgentDeviceProject)
        val claude = session.copy(id = "other", agent = "Claude Code", updatedAtMillis = 8)
        compose.runOnIdle { devices.value = listOf(first.copy(sessions = listOf(session, claude)), second) }
        assertPicker("Agent → 电脑 → 项目")
        group("Claude Code", 1).assertIsDisplayed()
        group("Codex", 2).performClick()
        val sources = deviceLabels(devices.value)
        group(sources.getValue("a"), 1).assertIsDisplayed()
        group(sources.getValue("b"), 1).performClick()
        group("Atlas", 1).performClick()
        leaf(sources.getValue("b")).performClick()
        compose.runOnIdle { assertEquals(listOf("b" to "same"), opened) }
    }

    @Test fun bothOffersOnePickerWhileCollapsedAndKeepsTheRecentRowsIndependent() {
        show(GroupOrder.DeviceAgentProject, steps = true)
        compose.onNodeWithText("组合").performClick()
        assertPicker("电脑 → Agent → 项目")
        group("Codex", 2).assertDoesNotExist()
        select(GroupOrder.AgentProjectDevice)
        assertPicker("Agent → 项目 → 电脑")
        group("Codex", 2).assertDoesNotExist()
        compose.onAllNodesWithText("Review").assertCountEquals(2)
        leaf(visibleSessions(devices.value).first().device).performClick()
        compose.runOnIdle { assertEquals(listOf("a" to "same"), opened) }
        clickGroup("项目", 2)
        compose.onNodeWithTag("session-browser-list").performScrollToNode(hasTestTag("group-order-picker"))
        assertPicker("Agent → 项目 → 电脑")
        clickGroup("Codex", 2)
        clickGroup("Atlas", 2)
        val source = visibleSessions(devices.value).last().device
        clickGroup(source, 1)
        clickInBrowser(hasTestTag("grouped-session-row") and hasText("Review") and
            hasText("$source · Codex · Atlas") and hasClickAction())
        compose.runOnIdle { assertEquals(listOf("a" to "same", "b" to "same"), opened) }
        clickInBrowser(hasText("最近") and hasClickAction())
        compose.onNodeWithTag("group-order-picker").assertDoesNotExist()
        compose.onAllNodesWithText("Review").assertCountEquals(2)
    }

    @Test fun projectAndBothKeepOrderPickerWhenSearchHasNoMatches() {
        show(GroupOrder.DeviceAgentProject)
        compose.onNodeWithContentDescription("搜索设备、Agent、项目或会话").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("missing")
        compose.onNodeWithText(compose.activity.getString(R.string.browser_none)).assertExists()
        select(GroupOrder.AgentProjectDevice)
        compose.onNodeWithText("组合").performClick()
        assertPicker("Agent → 项目 → 电脑")
        select(GroupOrder.ProjectAgentDevice)
        compose.onNode(hasSetTextAction()).assertTextContains("missing")
        compose.onNodeWithText(compose.activity.getString(R.string.browser_none)).assertExists()
        compose.onNodeWithText("清除筛选").performClick()
        assertPicker("项目 → Agent → 电脑")
        compose.onAllNodesWithText("Review").assertCountEquals(2)
    }

    @Test fun projectTreeMergesOnlyTheHeadersAndDropsRevokedClicks() {
        val (a, b) = visibleSessions(devices.value).map { it.device }
        assertNotEquals(a, b)
        show(GroupOrder.ProjectAgentDevice)
        group("Atlas", 2).performClick()
        leaf(a).assertDoesNotExist()
        compose.onNodeWithText("全部展开").performClick()
        group("Atlas", 2).assertExists()
        group("Codex", 2).assertExists()
        group(a, 1).assertExists()
        group(b, 1).assertExists()
        compose.onAllNodesWithText("Review").assertCountEquals(2)
        leaf(a).performScrollTo().performClick()
        leaf(b).performScrollTo().performClick()
        val stale = requireNotNull(leaf(b).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.runOnIdle { devices.value = listOf(first, second.copy(allowed = false)) }
        leaf(b).assertDoesNotExist()
        group(b, 1).assertDoesNotExist()
        group("Atlas", 1).assertExists()
        compose.runOnIdle { stale() }
        leaf(a).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf("a" to "same", "b" to "same", "a" to "same"), opened)
        }
    }

    @Test fun allSixOrdersReachTheRequestedDeviceAndReturnOneLevelAtATime() {
        val (a, b) = visibleSessions(devices.value).map { it.device }
        show(GroupOrder.DeviceAgentProject)
        compose.onNodeWithText("切换到逐级").performClick()
        for (order in GroupOrder.entries) {
            select(order)
            for ((id, device) in listOf("a" to a, "b" to b)) {
                // Independent expected paths, without consulting sessionGroups().
                val path = when (order) {
                    GroupOrder.DeviceAgentProject -> listOf(device, "Codex", "Atlas")
                    GroupOrder.DeviceProjectAgent -> listOf(device, "Atlas", "Codex")
                    GroupOrder.AgentDeviceProject -> listOf("Codex", device, "Atlas")
                    GroupOrder.AgentProjectDevice -> listOf("Codex", "Atlas", device)
                    GroupOrder.ProjectDeviceAgent -> listOf("Atlas", device, "Codex")
                    GroupOrder.ProjectAgentDevice -> listOf("Atlas", "Codex", device)
                }
                path.forEachIndexed { index, label ->
                    group(label, if (index < path.indexOf(device)) 2 else 1).performClick()
                }
                compose.onAllNodesWithText("Review").assertCountEquals(1)
                leaf(device).performClick()
                compose.runOnIdle { assertEquals(id to "same", opened.last()) }
                for (level in path.asReversed()) {
                    compose.onNodeWithText("上一级 · $level").performClick()
                }
                compose.onNodeWithText("上一级 · ", substring = true).assertDoesNotExist()
            }
        }
        compose.runOnIdle { assertEquals(12, opened.size) }
    }

    private fun filteredDevices(): List<LanDevice> {
        val flagged = session.copy(activity = "attention")
        return listOf(
            first.copy(sessions = listOf(flagged, session.copy(id = "busy", title = "Running", activity = "running"))),
            second.copy(sessions = listOf(flagged.copy(id = "other", project = "Orbit", title = "Elsewhere")))
        )
    }

    @Test fun globalShortcutAndSameNamedLeafResolveToDifferentPairedComputers() {
        // Same name, address, agent, project, title and session ID. Pairing order is
        // intentionally opposite to the attention-first list order.
        devices.value = listOf(first, second.copy(sessions = listOf(session.copy(activity = "attention"))))
        val labels = deviceLabels(devices.value)
        val a = labels.getValue("a")
        val b = labels.getValue("b")
        assertEquals("#1 · Desk · 192.168.1.2", a)
        assertEquals("#2 · Desk · 192.168.1.2", b)
        val prefs = Preferences(compose.activity).apply {
            chooseMode(BrowseMode.Projects)
            chooseSteps(true)
            chooseGroupOrder(GroupOrder.ProjectAgentDevice)
        }
        val selection = SessionSelection()
        compose.setContent {
            MaterialTheme {
                SessionBrowser(SessionFeed(visibleSessions(devices.value)) { row ->
                    selection.open(row, devices.value)
                    val selected = requireNotNull(selection.resolve(visibleSessions(devices.value)))
                    opened.add(selected.deviceId to selected.id)
                }, prefs) {}
            }
        }
        val jumpLabel = compose.activity.getString(R.string.browser_jump, "Review")
        val jump = compose.onNode(hasText(jumpLabel) and hasText("$b · Codex · Atlas") and hasClickAction())
        val staleJump = requireNotNull(jump.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        jump.performClick()
        compose.runOnIdle {
            assertEquals(listOf("b" to "same"), opened)
            selection.close()
        }
        clickGroup("Atlas", 2)
        clickGroup("Codex", 2)
        clickGroup(a, 1)
        compose.onNodeWithText(jumpLabel).assertDoesNotExist()
        compose.onNodeWithText("$b · Codex · Atlas").assertDoesNotExist()
        val path = "Atlas → Codex → $a"
        compose.onNodeWithTag("session-browser-list").performScrollToNode(hasText(path))
        compose.onNodeWithText(path).assertIsDisplayed()
        compose.runOnIdle { staleJump() }
        clickInBrowser(hasTestTag("grouped-session-row") and hasText("Review") and
            hasText("$a · Codex · Atlas") and hasClickAction())
        compose.runOnIdle {
            assertEquals(listOf("b" to "same", "a" to "same"), opened)
            assertEquals("a", selection.resolve(visibleSessions(devices.value))?.deviceId)
        }
        for (label in listOf(a, "Codex", "Atlas")) {
            clickInBrowser(hasText("上一级 · $label") and hasClickAction())
        }
        compose.onNodeWithTag("session-browser-list").performScrollToNode(hasText(jumpLabel))
        jump.assertIsDisplayed()
    }

    @Test fun returningFromDevicesRestoresSearchAndAttentionTogether() {
        val prefs = Preferences(compose.activity).apply {
            chooseMode(BrowseMode.Projects)
            chooseGroupOrder(GroupOrder.ProjectDeviceAgent)
            chooseSteps(false)
        }
        val feed = SessionFeed(visibleSessions(filteredDevices())) {}
        val tab = mutableStateOf("Sessions")
        compose.setContent {
            MaterialTheme {
                val filters = remember { BrowserFilter() }
                val pages = rememberSaveableStateHolder()
                pages.SaveableStateProvider(tab.value) {
                    if (tab.value == "Sessions") {
                        SessionBrowser(feed, prefs, filters = filters) { tab.value = "Devices" }
                    }
                }
            }
        }
        compose.onNodeWithText("需关注 · 2").performClick()
        compose.onNodeWithContentDescription("搜索设备、Agent、项目或会话").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Atl")
        group("Atlas", 1).assertExists()
        val context = compose.activity
        clickInBrowser(hasText(context.getString(R.string.activity_filter_scope)) and
            hasText(context.getString(R.string.browser_count, 1)) and hasClickAction())
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("Review").assertDoesNotExist()
        compose.runOnIdle { tab.value = "Sessions" }
        compose.onNode(hasSetTextAction()).assertTextContains("Atl")
        compose.onNodeWithText("需关注 · 1").assertIsSelected()
        group("Atlas", 1).assertExists()
        val restoredLeaf = hasTestTag("grouped-session-row") and leafMatcher(feed.sessions.first().device)
        compose.onNodeWithTag("session-browser-list").performScrollToNode(restoredLeaf)
        compose.onNode(restoredLeaf).assertIsDisplayed()
        compose.onNodeWithText("Running").assertDoesNotExist()
        compose.onNodeWithText("Elsewhere").assertDoesNotExist()
    }

    @Test fun changingOrderResetsThePathButKeepsSearchAndAttentionAcrossModes() {
        devices.value = filteredDevices()
        val source = visibleSessions(devices.value).first().device
        show(GroupOrder.ProjectDeviceAgent, steps = true)
        compose.onNodeWithText("需关注 · 2").performClick()
        compose.onNodeWithContentDescription("搜索设备、Agent、项目或会话").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Atl")
        group("Atlas", 1).performClick()
        group(source, 1).assertExists()
        // Atlas remains a valid root key in both orders. Only an explicit path reset
        // takes us back to the project list instead of silently changing its children.
        select(GroupOrder.ProjectAgentDevice)
        compose.onNode(hasSetTextAction()).assertTextContains("Atl")
        compose.onNodeWithText("需关注 · 1").assertIsSelected()
        compose.onNodeWithText("上一级 · ", substring = true).assertDoesNotExist()
        group("Atlas", 1).performClick()
        group("Codex", 1).assertExists()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        group("Atlas", 1).assertExists()
        compose.onNodeWithText("切换到树形").performClick()
        group("Atlas", 1).assertExists()
        compose.onNodeWithText("Running").assertDoesNotExist()
        compose.onNodeWithText("Elsewhere").assertDoesNotExist()
        clickInBrowser(hasTestTag("grouped-session-row") and leafMatcher(source))
        compose.runOnIdle { assertEquals(listOf("a" to "same"), opened) }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h568dp-port-mdpi")
    fun narrowDarkPickerRestoresTheSelectedOrderAfterActivityRecreation() {
        // BrowserFixtureActivity has no onCreate content, so mount it on each new instance.
        fun mount() = compose.activityRule.scenario.onActivity { activity ->
            val prefs = Preferences(activity)
            activity.setContent { MaterialTheme(colorScheme = darkColorScheme()) { GroupOrderPicker(prefs) } }
        }
        mount()
        compose.onNodeWithTag("group-order-picker").assert(hasText("电脑 → Agent → 项目"))
        select(GroupOrder.ProjectAgentDevice)
        compose.onNodeWithTag("group-order-picker").assert(hasText("项目 → Agent → 电脑"))
        compose.activityRule.scenario.recreate()
        mount()
        compose.onNodeWithTag("group-order-picker").assert(hasText("项目 → Agent → 电脑")).performClick()
        compose.onNodeWithTag("group-order-ProjectAgentDevice").performScrollTo().assertIsSelected()
    }
}
