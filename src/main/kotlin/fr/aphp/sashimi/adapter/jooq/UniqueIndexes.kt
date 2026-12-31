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
internal fun List<MatchResult>.areColumns(): Boolean =
    commaSeparated().all { key ->
        key.word(0) !in setOf("CASE", "NULL") && key.indices.all { key.isName(it) || it > 1 && key.word(it) == "." }
    }

/** The tokens of index keys that name columns, and the commas between them. */
internal fun List<MatchResult>.columnTokens(): List<MatchResult> =
    filterIndexed { index, token -> token.value == "," || index == 0 || this[index - 1].value == "," }
