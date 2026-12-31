package fr.aphp.sashimi.adapter.jooq

/** Keyword lookups on the tokens of one statement, comments excluded. */
internal fun List<MatchResult>.word(index: Int): String? = getOrNull(index)?.value?.uppercase()

internal val identifier = Regex("""[\p{L}_$#][\p{L}\d_$#]*|"(?:""|[^"])*+"|`[^`]*`""")

internal fun List<MatchResult>.isName(index: Int): Boolean = getOrNull(index)?.value?.matches(identifier) == true

/** Index after the possibly qualified name that starts at [start]. */
internal fun List<MatchResult>.nameEnd(start: Int): Int {
    var end = start + 1
    while (word(end) == "." && isName(end + 1)) end += 2
    return end
}

internal fun List<MatchResult>.createsUniqueIndex(): Boolean = word(0) == "CREATE" && word(1) == "UNIQUE"

/** At most this many words, known or not, between `CREATE [OR REPLACE]` and `TABLE`. */
private const val MAX_TABLE_MODIFIERS = 2

/** Index of the word after `TABLE` in a CREATE TABLE of any kind, or null for any other statement. */
internal fun List<MatchResult>.createTableStart(): Int? {
    val modifiers = if (word(1) == "OR" && word(2) == "REPLACE") 2 else 0
    val candidates = (1..1 + MAX_TABLE_MODIFIERS).map { it + modifiers }
    return candidates.firstOrNull { word(0) == "CREATE" && word(it) == "TABLE" }?.let { it + 1 }
}

// Index that is never a token, so isName() rejects it.
private const val NO_TARGET = -1

/** Index of the name after an optional `IF [NOT] EXISTS` and `ONLY`. */
internal fun List<MatchResult>.skipTableModifiers(
    start: Int,
    inAlter: Boolean,
): Int {
    var index = start
    if (word(index) == "IF") {
        index++
        val notExists = word(index) == "NOT"
        if (notExists) index++
        if (word(index) != "EXISTS") return start
        index++
        // IF NOT EXISTS is a CREATE condition: an ALTER carrying it is not valid SQL and has no target.
        if (notExists && inAlter) index = NO_TARGET
    }
    if (word(index) == "ONLY") index++
    return index
}
