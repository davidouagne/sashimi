package fr.aphp.sashimi.adapter.jooq

/** Text after the closing column-list parenthesis; [keyword] is null when it is not a plain word. */
internal data class TrailingAttributes(
    val start: Int,
    val keyword: String?,
)

/** Finds the text jOOQ may reject after a CREATE TABLE or CREATE INDEX column list opened at [opening]. */
internal fun List<MatchResult>.trailingAttributes(
    opening: Int?,
    source: CharSequence,
): TrailingAttributes? {
    val closing = opening?.takeIf { getOrNull(it)?.value == "(" }?.let(::closingParenthesis) ?: return null
    // Earlier clause removal may already have blanked TABLESPACE or LOGGING.
    val keyword = (closing + 1..lastIndex).firstOrNull { source[this[it].range.first] != ' ' }
    return keyword?.let {
        val start = this[closing].range.last + 1 - first().range.first
        TrailingAttributes(start, this[it].value.takeIf(attributeKeyword::matches)?.uppercase())
    }
}

private val attributeKeyword = Regex("[A-Za-z][A-Za-z0-9_]*")
