package dev.clawd.companion

/** A notice is deliberately unrelated to a request or session identifier. */
internal class DecisionNotices(private val now: () -> Long = android.os.SystemClock::elapsedRealtime) {
    private val current = mutableMapOf<String, String>()
    private val seen = mutableMapOf<Pair<String, String>, Long>()

    fun update(device: String, token: String?): BackgroundAlertChange {
        val time = now()
        // A share can only remain valid for one minute on the host.
        seen.entries.removeAll { it.value <= time }
        if (token == null) {
            val removed = current.remove(device)
            return if (removed != null && current.isEmpty()) BackgroundAlertChange.Clear else BackgroundAlertChange.None
        }
        current[device] = token
        return if (seen.putIfAbsent(device to token, time + 120_000L) == null) BackgroundAlertChange.Show else BackgroundAlertChange.None
    }

    fun updateSources(device: String, codex: String?, claude: String?): BackgroundAlertChange {
        val changes = listOf(update(device, codex), update("claude:$device", claude))
        return when {
            BackgroundAlertChange.Show in changes -> BackgroundAlertChange.Show
            current.isEmpty() && BackgroundAlertChange.Clear in changes -> BackgroundAlertChange.Clear
            else -> BackgroundAlertChange.None
        }
    }

    fun hide() = current.clear()
}
