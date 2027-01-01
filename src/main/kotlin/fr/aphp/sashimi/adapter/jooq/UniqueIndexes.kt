package fr.aphp.sashimi.adapter.jooq

/** Index of the parenthesis that opens the keys of a CREATE UNIQUE INDEX on a table named before [tableEnd]. */
internal fun List<MatchResult>.indexKeysStart(tableEnd: Int): Int? {
    // PostgreSQL's ON name USING btree (…).
    val opening = if (word(tableEnd) == "USING") tableEnd + 2 else tableEnd
    return opening.takeIf { word(it) == "(" }
}

/** The index name without its schema, or null: PostgreSQL can choose it. */
internal fun List<MatchResult>.indexName(): String? {
    val afterIndex = indexOfFirst { it.value.equals("INDEX", ignoreCase = true) } + 1
    val modifiers = if (word(afterIndex) == "CONCURRENTLY") afterIndex + 1 else afterIndex
    val start = skipTableModifiers(modifiers, inAlter = false)
    return if (word(start) != "ON" && isName(start)) this[nameEnd(start) - 1].value else null
}

/**
 * True when these index keys are whole columns, possibly with a sort order, a collation or an operator class.
 * A column prefix, such as MySQL's `name(10)`, is an expression.
 */
internal fun List<MatchResult>.areColumns(): Boolean = commaSeparated().all { it.isColumn() }

private fun List<MatchResult>.isColumn(): Boolean {
    val hasOnlyNames = indices.all { isName(it) || it > 1 && word(it) == "." }
    return hasOnlyNames && word(0) !in setOf("CASE", "NULL")
}

/** The names of the whole columns among these index keys. */
internal fun List<MatchResult>.wholeColumns(): List<String> {
    val columns = commaSeparated().filter { it.isColumn() }
    return columns.map { it.first().value }
}

/** The tokens of index keys that name columns, and the commas between them. */
internal fun List<MatchResult>.columnTokens(): List<MatchResult> =
    filterIndexed { index, token -> token.value == "," || index == 0 || this[index - 1].value == "," }
