package com.nuvio.app.features.library

// Accent folding adapted from BestCine v1.1.25.
internal fun normalizeLibrarySearchText(value: String): String {
    if (value.isBlank()) return ""
    val sb = StringBuilder(value.length)
    var lastWasSpace = true
    for (ch in value.trim().lowercase()) {
        val mapped = when (ch) {
            'á', 'à', 'â', 'ã', 'ä', 'å' -> 'a'
            'é', 'è', 'ê', 'ë' -> 'e'
            'í', 'ì', 'î', 'ï' -> 'i'
            'ó', 'ò', 'ô', 'õ', 'ö' -> 'o'
            'ú', 'ù', 'û', 'ü' -> 'u'
            'ç' -> 'c'
            'ñ' -> 'n'
            else -> ch
        }
        if (mapped.isWhitespace()) {
            if (!lastWasSpace) {
                sb.append(' ')
                lastWasSpace = true
            }
        } else {
            sb.append(mapped)
            lastWasSpace = false
        }
    }
    return sb.toString().trim()
}

internal fun filterLibrarySectionsByQuery(
    sections: List<LibrarySection>,
    query: String,
): List<LibrarySection> {
    val tokens = query.titleSearchTokens()
    if (tokens.isEmpty()) return sections
    return sections.mapNotNull { section ->
        val filteredItems = section.items.filter { it.name.matchesTitle(tokens) }
        if (filteredItems.isEmpty()) null else section.copy(items = filteredItems)
    }
}

internal fun LibraryVerticalProjection.withTitleQuery(query: String): LibraryVerticalProjection {
    val tokens = query.titleSearchTokens()
    if (tokens.isEmpty()) return this
    return copy(entries = entries.filter { it.item.name.matchesTitle(tokens) })
}

private fun String.titleSearchTokens(): List<String> =
    normalizeLibrarySearchText(this).takeIf(String::isNotEmpty)?.split(' ').orEmpty()

private fun String.matchesTitle(tokens: List<String>): Boolean {
    val title = normalizeLibrarySearchText(this)
    return tokens.all(title::contains)
}
