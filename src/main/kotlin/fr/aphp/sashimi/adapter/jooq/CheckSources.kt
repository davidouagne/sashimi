package fr.aphp.sashimi.adapter.jooq

private val whitespace = Regex("""\s+""")

// Collapsing a line break would let a line comment swallow the rest of the condition.
// Block comments are matched first so that a "--" inside one is kept.
private val comment = Regex("""(?<block>/\*[\s\S]*?\*/)|(?:--|#)[^\r\n]*""")

/**
 * The [text] of a CHECK condition, or of a unique index when [isUniqueness].
 * Unless it is [readable], jOOQ got [NEUTRAL_CONDITION] in its place.
 */
internal data class CheckSource(
    val text: String,
    val readable: Boolean,
    val isUniqueness: Boolean = false,
)

internal const val NEUTRAL_CONDITION = "1=1"

/** Replaces [condition] when jOOQ cannot read it, and returns whether it was left as it is. */
private fun StringBuilder.neutralizeUnlessReadable(
    condition: List<MatchResult>,
    isReadable: (String) -> Boolean,
): Boolean {
    if (condition.isEmpty()) return true
    val range = condition.first().range.first..condition.last().range.last
    // A shorter text is no condition: jOOQ rejects it with its location.
    val readable = range.count() < NEUTRAL_CONDITION.length || isReadable(substring(range))
    if (!readable) {
        blankRange(range)
        replace(range.first, range.first + NEUTRAL_CONDITION.length, NEUTRAL_CONDITION)
    }
    return readable
}

/**
 * Captures the CHECK conditions and makes neutral in [source] those that are not [isReadable].
 *
 * DdlScript keeps each literal and quoted identifier in one token. Comments are
 * in the gaps, so their parentheses never affect the depth. Read those gaps
 * from the original DDL before any MySQL escaping or ALTER rewrites. Line
 * comments are dropped there; block comments are kept.
 */
internal fun List<MatchResult>.captureChecks(
    sql: String,
    source: StringBuilder,
    isReadable: (String) -> Boolean,
): List<CheckSource> {
    val conditions = mutableListOf<CheckSource>()
    var index = 0
    while (index < lastIndex) {
        val opening = index + 1
        if (this[index].value.equals("CHECK", ignoreCase = true) && this[opening].value == "(") {
            val closing = closingParenthesis(opening) ?: break
            val readable = source.neutralizeUnlessReadable(subList(opening + 1, closing), isReadable)
            conditions.add(CheckSource(conditionText(sql, opening, closing), readable))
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

/** The source text between two tokens, whitespace collapsed. [closing] may be the end of the statement. */
internal fun List<MatchResult>.conditionText(
    sql: String,
    opening: Int,
    closing: Int,
): String =
    buildString {
        var offset = this@conditionText[opening].range.last + 1
        for (index in opening + 1..closing) {
            val token = this@conditionText.getOrNull(index) ?: break
            val gap = sql.substring(offset, token.range.first)
            append(gap.replace(comment) { it.groups["block"]?.value ?: " " }.replace(whitespace, " "))
            if (index != closing) append(token.value)
            offset = token.range.last + 1
        }
    }.trim()
