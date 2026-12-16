package dev.clawd.companion

enum class Page { Workspace, Browse, Devices }

/** The devices shortcut returns to its caller. Selecting a tab starts a new route. */
data class Navigation(
    val page: Page = Page.Workspace,
    val returnTo: Page = Page.Workspace,
) {
    fun select(target: Page) = if (target == page) this else Navigation(target)

    fun openDevices() = if (page == Page.Devices) this else Navigation(Page.Devices, page)

    fun back(): Navigation? = when (page) {
        Page.Workspace -> null
        Page.Browse -> Navigation()
        Page.Devices -> Navigation(returnTo.takeIf { it == Page.Browse } ?: Page.Workspace)
    }

    companion object {
        fun restore(page: String?, returnTo: String?): Navigation {
            val current = Page.entries.find { it.name == page } ?: Page.Workspace
            val origin = if (current == Page.Devices && returnTo == Page.Browse.name) {
                Page.Browse
            } else {
                Page.Workspace
            }
            return Navigation(current, origin)
        }
    }
}
