package dev.clawd.companion

import com.google.gson.JsonElement
import com.google.gson.JsonObject

internal enum class NoticeActivity(val wire: String) {
    Attention("attention"), Interrupted("interrupted"), Running("running"), Done("done"), Idle("idle")
}

internal data class BackgroundNoticeState(val epoch: String, val items: Map<String, NoticeActivity>)

private val epochPattern = Regex("[a-f0-9]{32}")
private val idPattern = Regex("[A-Za-z0-9_-]{1,64}")
private val activities = NoticeActivity.entries.associateBy(NoticeActivity::wire)

private fun JsonElement?.wireString(): String? =
    if (this?.isJsonPrimitive == true && asJsonPrimitive.isString) asString else null

// The LAN envelope is checked before this function. Parse the entire snapshot
// before updating any baseline, including the identity uniqueness check.
internal fun parseBackgroundNoticeState(response: JsonObject): BackgroundNoticeState {
    if (response.keySet() != setOf("v", "ok", "epoch", "items")) throw LanFailure("invalid")
    val epoch = response.get("epoch").wireString()?.takeIf(epochPattern::matches) ?: throw LanFailure("invalid")
    val rows = response.get("items")?.takeIf { it.isJsonArray }?.asJsonArray ?: throw LanFailure("invalid")
    if (rows.size() > 64) throw LanFailure("invalid")
    val items = mutableMapOf<String, NoticeActivity>()
    for (value in rows) {
        if (!value.isJsonObject) throw LanFailure("invalid")
        val row = value.asJsonObject
        if (row.keySet() != setOf("id", "activity")) throw LanFailure("invalid")
        val id = row.get("id").wireString()?.takeIf(idPattern::matches) ?: throw LanFailure("invalid")
        val activity = activities[row.get("activity").wireString()] ?: throw LanFailure("invalid")
        if (items.put(id, activity) != null) throw LanFailure("invalid")
    }
    return BackgroundNoticeState(epoch, items.toMap())
}
