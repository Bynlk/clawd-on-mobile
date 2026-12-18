package dev.clawd.companion

internal enum class BackgroundAlertChange { None, Show, Clear }

/** The notification publisher receives a change only. Source data stays in memory here. */
internal class BackgroundAlertTracker {
    private data class Visible(val source: String, val epoch: String, val items: Map<String, NoticeActivity>)
    private val baselines = mutableMapOf<String, BackgroundNoticeState>()
    private var visible: Visible? = null

    fun update(source: String, state: BackgroundNoticeState?): BackgroundAlertChange {
        val previous = if (state == null) baselines.remove(source) else baselines.put(source, state)
        val changes = if (state != null && previous?.epoch == state.epoch) {
            state.items.filter { (id, kind) ->
                (kind == NoticeActivity.Attention || kind == NoticeActivity.Interrupted) &&
                    previous.items[id]?.let { it != kind } == true
            }
        } else emptyMap()
        if (state != null && changes.isNotEmpty()) {
            visible = Visible(source, state.epoch, changes)
            return BackgroundAlertChange.Show
        }
        val current = visible
        if (current?.source == source && (current.epoch != state?.epoch ||
                current.items.none { (id, kind) -> state?.items?.get(id) == kind })) {
            visible = null
            return BackgroundAlertChange.Clear
        }
        return BackgroundAlertChange.None
    }
}
