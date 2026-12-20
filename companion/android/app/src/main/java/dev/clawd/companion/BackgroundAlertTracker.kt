package dev.clawd.companion

internal enum class BackgroundAlertChange { None, Show, Clear }

/** The notification publisher receives a change only. Source data stays in memory here. */
internal class BackgroundAlertTracker {
    private val baselines = mutableMapOf<String, BackgroundNoticeState>()
    private val active = mutableMapOf<String, Map<String, NoticeActivity>>()

    fun update(source: String, state: BackgroundNoticeState?): BackgroundAlertChange {
        val hadActive = active.isNotEmpty()
        val previous = if (state == null) baselines.remove(source) else baselines.put(source, state)
        if (state != null && previous?.epoch == state.epoch) {
            val retained = active[source].orEmpty().filter { (id, kind) -> state.items[id] == kind }
            val changes = state.items.filter { (id, kind) ->
                (kind == NoticeActivity.Attention || kind == NoticeActivity.Interrupted) &&
                    previous.items[id]?.let { it != kind } == true
            }
            if (retained.isEmpty() && changes.isEmpty()) active.remove(source)
            else active[source] = retained + changes
            if (changes.isNotEmpty()) return BackgroundAlertChange.Show
        } else {
            active.remove(source)
        }
        return if (hadActive && active.isEmpty()) BackgroundAlertChange.Clear else BackgroundAlertChange.None
    }
}
