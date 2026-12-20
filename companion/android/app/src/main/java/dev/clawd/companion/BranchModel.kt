package dev.clawd.companion

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope

internal enum class ThemeMode { System, Light, Dark, Oled }
internal enum class Language { System, Chinese, English }
internal enum class SessionDensity { Standard, Compact }
internal enum class BrowseMode(val label: Int) {
    Recent(R.string.browser_recent), Projects(R.string.browser_projects), Both(R.string.browser_both)
}

/** Store stable names rather than ordinals, so a later reorder cannot change a user's choices. */
internal class Preferences(context: Context) {
    private val store = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    private inline fun <reified T : Enum<T>> load(key: String, fallback: T): T {
        val name = store.all[key] as? String ?: return fallback
        return enumValues<T>().firstOrNull { it.name == name } ?: fallback
    }

    var hideAlertKind by mutableStateOf(store.all["hideAlertKind"]?.let { it != false } ?: false)
        private set

    fun chooseHideAlertKind(enabled: Boolean) {
        hideAlertKind = enabled
        store.edit().putBoolean("hideAlertKind", enabled).apply()
    }

    var foregroundNotices by mutableStateOf(store.all["foregroundNotices"] as? Boolean ?: false)
        private set

    fun chooseForegroundNotices(enabled: Boolean) {
        foregroundNotices = enabled
        store.edit().putBoolean("foregroundNotices", enabled).apply()
    }

    var theme by mutableStateOf(load("theme", ThemeMode.System))
        private set
    var language by mutableStateOf(load("language", Language.System))
        private set
    var sessionDensity by mutableStateOf(load("sessionDensity", SessionDensity.Standard))
        private set
    var mode by mutableStateOf(load("mode", BrowseMode.Projects))
        private set
    var groupOrder by mutableStateOf(load("groupOrder", GroupOrder.DeviceAgentProject))
        private set
    var steps by mutableStateOf(store.all["steps"] as? Boolean ?: false)
        private set

    fun chooseTheme(value: ThemeMode) {
        theme = value
        store.edit().putString("theme", value.name).apply()
    }

    fun chooseLanguage(value: Language) {
        language = value
        store.edit().putString("language", value.name).apply()
    }

    fun chooseSessionDensity(value: SessionDensity) {
        sessionDensity = value
        store.edit().putString("sessionDensity", value.name).apply()
    }

    fun resetAppearance() {
        store.edit().remove("theme").remove("language").apply()
        theme = ThemeMode.System
        language = Language.System
    }

    fun chooseMode(value: BrowseMode) {
        mode = value
        store.edit().putString("mode", value.name).apply()
    }

    fun chooseGroupOrder(value: GroupOrder) {
        groupOrder = value
        store.edit().putString("groupOrder", value.name).apply()
    }

    fun chooseSteps(value: Boolean) {
        steps = value
        store.edit().putBoolean("steps", value).apply()
    }

    val hasCustomBrowsing: Boolean
        get() = mode != BrowseMode.Projects || steps || groupOrder != GroupOrder.DeviceAgentProject ||
            sessionDensity != SessionDensity.Standard

    fun resetBrowsing() {
        store.edit().remove("mode").remove("steps").remove("groupOrder").remove("sessionDensity").apply()
        mode = BrowseMode.Projects
        steps = false
        groupOrder = GroupOrder.DeviceAgentProject
        sessionDensity = SessionDensity.Standard
    }
}

/** No Activity references. Imports survive configuration changes and stop with the owner. */
internal class BranchModel(application: Application) : AndroidViewModel(application) {
    val lan = LanController(application, viewModelScope, relayRoutes = BackgroundAlertsRuntime.relayRoutes)
    val preferences = Preferences(application)
    val pets = PetLibrary(application, viewModelScope)
}
