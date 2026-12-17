package dev.clawd.companion

import dev.clawd.companion.protocol.Target
import java.util.Collections

enum class DemoStatus {
    Pending, Running, Queued, Unknown, Handled, ReadOnly, Offline, Approved, Denied,
}

data class DemoSession(
    val target: Target,
    val computer: String,
    val environment: String,
    val agent: String,
    val path: String,
    val title: String,
    val status: DemoStatus,
    val command: String? = null,
    val dangerous: Boolean = false,
    val chatCapable: Boolean = false,
) {
    val chatAvailable: Boolean
        get() = chatCapable && when (status) {
            DemoStatus.Running, DemoStatus.Approved, DemoStatus.Denied -> true
            else -> false
        }
}

private val DemoStatus.priority: Int
    get() = when (this) {
        DemoStatus.Pending -> 0
        DemoStatus.Unknown -> 1
        DemoStatus.Running -> 2
        DemoStatus.Queued -> 3
        DemoStatus.Handled, DemoStatus.Approved, DemoStatus.Denied -> 4
        DemoStatus.ReadOnly -> 5
        DemoStatus.Offline -> 6
    }

/** Construct only after explicit opt-in. Dropping the instance discards every local action. */
class DemoState private constructor(
    rows: List<DemoSession>,
    private val selection: Target? = null,
    private val checks: Set<Target> = emptySet(),
) {
    val sessions: List<DemoSession> = Collections.unmodifiableList(rows)
    val selected: DemoSession? = sessions.firstOrNull { it.target == selection }
    val pendingCount: Int = sessions.count { it.status == DemoStatus.Pending }
    val aggregate: List<DemoSession> = sessions.sortedBy { it.status.priority }
    val groups: List<List<DemoSession>> = sessions.groupBy {
        listOf(it.target.computer, it.target.agent, it.target.environment, it.path)
    }.values.toList()

    fun open(target: Target): DemoState {
        if (selection == target || sessions.none { it.target == target }) return this
        return DemoState(sessions, target, checks)
    }

    fun back(): DemoState = if (selection == null) this else DemoState(sessions, null, checks)

    fun decide(target: Target, approve: Boolean, confirmed: Boolean = false): DemoState {
        if (!confirmed || target != selection || selected?.status != DemoStatus.Pending) return this
        val result = if (approve) DemoStatus.Approved else DemoStatus.Denied
        return DemoState(sessions.map { if (it.target == target) it.copy(status = result) else it }, target, checks)
    }

    fun checked(target: Target): Boolean = target in checks

    fun check(target: Target): DemoState {
        if (target != selection || selected?.status != DemoStatus.Unknown || checked(target)) return this
        // There is no live peer. A local check cannot upgrade an unknown result to success.
        return DemoState(sessions, target, checks + target)
    }

    companion object {
        fun start(): DemoState {
            fun desktop(session: String, agent: String, wsl: Boolean = false) =
                Target("pc-a", if (wsl) "wsl-ubuntu" else "windows", agent, "default", session, 1)
            fun laptop(session: String, agent: String) =
                Target("pc-b", "macos", agent, "default", session, 1)

            return DemoState(listOf(
                DemoSession(
                    desktop("heartbeat", "claude-code"), "主力台式机", "Windows", "Claude Code",
                    "D:\\dev\\clawd-app", "修复权限心跳超时", DemoStatus.Pending, command = "npm test", chatCapable = true,
                ),
                DemoSession(
                    desktop("notes", "claude-code"), "主力台式机", "Windows", "Claude Code",
                    "D:\\dev\\docs-hub", "更新发版说明", DemoStatus.Handled,
                ),
                DemoSession(
                    desktop("build", "codex-cli"), "主力台式机", "Windows", "Codex CLI",
                    "D:\\dev\\clawd-app", "清理构建缓存脚本", DemoStatus.Pending,
                    command = "删除项目内的 dist/ 目录", dangerous = true,
                ),
                DemoSession(
                    desktop("orders", "codex-desktop"), "主力台式机", "Windows", "Codex Desktop",
                    "D:\\dev\\pay-core", "订单对账重试逻辑", DemoStatus.Queued,
                ),
                DemoSession(
                    desktop("styles", "antigravity-cli", wsl = true), "主力台式机", "WSL · Ubuntu", "Antigravity CLI",
                    "/home/demo/dev/clawd-app", "样式微调记录", DemoStatus.ReadOnly,
                ),
                DemoSession(
                    laptop("tablet", "claude-code"), "出差轻薄本", "macOS", "Claude Code",
                    "/Users/demo/work/clawd-app", "同步平板端导航", DemoStatus.Running, chatCapable = true,
                ),
                DemoSession(
                    laptop("build", "codex-cli"), "出差轻薄本", "macOS", "Codex CLI",
                    "/Users/demo/work/clawd-app", "排查构建依赖冲突", DemoStatus.Unknown,
                ),
                DemoSession(
                    laptop("icons", "codex-desktop"), "出差轻薄本", "macOS", "Codex Desktop",
                    "/Users/demo/lab/pixel-kit", "导出像素图标", DemoStatus.Offline,
                ),
            ))
        }
    }
}
