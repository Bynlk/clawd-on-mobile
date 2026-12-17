package dev.clawd.companion

/** Width available to the session page after display insets, before the phone width cap. */
internal fun useSessionPanes(widthDp: Int): Boolean = widthDp >= 840
