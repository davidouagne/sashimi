package fr.aphp.sashimi.adapter.jooq

private val quotedTable = Regex("""\n\h*CREATE\s+(?:\w+\s+){0,2}TABLE\s""", RegexOption.IGNORE_CASE)

/** True when a dropped statement seems to contain a table: after a missing separator or an unbalanced quote. */
internal fun List<MatchResult>.hidesTable(): Boolean = any { it.quotesTable() } || indices.any { declaresTable(it) }

private fun MatchResult.quotesTable(): Boolean = value.first() in setOf('\'', '"') && quotedTable.containsMatchIn(value)

private fun List<MatchResult>.declaresTable(index: Int): Boolean {
    if (index == 0 || word(index) != "CREATE" || word(index - 1) in listStarts) return false
    val statement = subList(index, size)
    val name = statement.createTableStart()?.let { statement.skipTableModifiers(it, inAlter = false) }
    return name != null && statement.word(statement.nameEnd(name)) == "("
}
