package fr.aphp.sashimi.adapter.jooq

private val whitespace = Regex("""\s+""")

// Collapsing a line break would let a line comment swallow the rest of the condition.
// Block comments are matched first so that a "--" inside one is kept.
private val comment = Regex("""(?<block>/\*[\s\S]*?\*/)|(?:--|#)[^\r\n]*""")

/**
 * DdlScript keeps each literal and quoted identifier in one token. Comments are
 * in the gaps, so their parentheses never affect the depth. Read those gaps
 * from the original DDL before any MySQL escaping or ALTER rewrites. Line
 * comments are dropped there; block comments are kept.
 */
internal fun List<MatchResult>.extractCheckConditions(sql: String): List<String> {
    val conditions = mutableListOf<String>()
    var index = 0
    while (index < lastIndex) {
        val opening = index + 1
        if (this[index].value.equals("CHECK", ignoreCase = true) && this[opening].value == "(") {
            val closing = closingParenthesis(opening) ?: break
            conditions.add(conditionText(sql, opening, closing))
            index = closing
        }
        index++
    }
    return conditions
}

internal fun List<MatchResult>.closingParenthesis(opening: Int): Int? {
    var depth = 1
    for (index in opening + 1..lastIndex) {
        when (this[index].value) {
            "(" -> depth++
            ")" -> depth--
        }
        if (depth == 0) return index
    }
    return null
}

/** Index after the parenthesis group that starts at [opening], or [opening] when there is none. */
internal fun List<MatchResult>.groupEnd(opening: Int): Int =
    if (word(opening) == "(") closingParenthesis(opening)?.let { it + 1 } ?: size else opening

private fun List<MatchResult>.conditionText(
    sql: String,
    opening: Int,
    closing: Int,
): String =
    buildString {
        var offset = this@conditionText[opening].range.last + 1
        for (index in opening + 1..closing) {
            val token = this@conditionText[index]
            val gap = sql.substring(offset, token.range.first)
            append(gap.replace(comment) { it.groups["block"]?.value ?: " " }.replace(whitespace, " "))
            if (index != closing) append(token.value)
            offset = token.range.last + 1
        }
    }.trim()
