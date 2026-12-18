package dev.clawd.companion

private val ambiguousPathCharacter = Regex("""[\p{Cc}\p{Cf}\p{Cs}:*?"<>|]""")
private val windowsDevice = Regex("(?i)(con|prn|aux|nul|conin\\$|conout\\$|(?:com|lpt)[0-9¹²³])")

/** Treat the result as a text reference, never as a file access grant. */
internal fun projectRelativePath(input: String): String? {
    if (input.length > 240 || ambiguousPathCharacter.containsMatchIn(input)) return null
    val path = input.trim().replace('\\', '/')
    if (path.startsWith('~')) return null
    if (path.split('/').any { part ->
        part.isEmpty() || part != part.trim() || part.endsWith('.') ||
            windowsDevice.matches(part.substringBefore('.').trimEnd())
    }) return null
    return path
}
