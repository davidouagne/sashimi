package fr.aphp.sashimi.parser

/** Keep source offsets stable by blanking clause tokens, leaving intervening comments alone. */
internal class DdlScript(
    sql: String,
) {
    data class Statement(
        val sql: String,
        val offset: Int,
        val table: String?,
    )

    val statements = mutableListOf<Statement>()
    val ignored = sortedSetOf<String>()
    private val source = StringBuilder(sql)
    private val tokens = mutableListOf<MatchResult>()

    init {
        for (match in token.findAll(sql)) {
            when {
                match.value == ";" -> cleanStatement()
                match.groups[1] == null -> tokens.add(match)
            }
        }
        cleanStatement()
    }

    private fun cleanStatement() {
        if (tokens.isEmpty()) return
        val start = tokens.first().range.first
        val end = tokens.last().range.last + 1
        if (word(0) == "CREATE" && word(1) in createKinds) removeClauses()
        val text = source.substring(start, end)
        statements.add(Statement(text, start, tableName.find(text)?.groupValues?.get(1)))
        tokens.clear()
    }

    private fun removeClauses() {
        var depth = 0
        // Names in the CREATE header (including unquoted LOGGING) are never clauses.
        var i = tokens.indexOfFirst { it.value == "(" }
        if (i < 0) return
        while (i < tokens.size) {
            when (word(i)) {
                "(" -> depth++
                ")" -> depth--
            }
            val clause = clauseAt(i, depth)
            if (clause == null) {
                i++
            } else {
                ignored.add(clause)
                i = erase(i, clause)
            }
        }
    }

    private fun word(index: Int): String? = tokens.getOrNull(index)?.value?.uppercase()

    private fun clauseAt(
        i: Int,
        depth: Int,
    ): String? {
        val keyword = word(i)
        val previous = word(i - 1)
        return when {
            depth > 1 || previous in namePrefixes -> null
            depth == 0 && keyword in logging -> keyword
            depth == 0 && keyword == "TABLESPACE" && isName(i + 1) -> keyword
            keyword == "USING" && word(i + 1) == "INDEX" && isName(i + 2) -> "USING INDEX"
            keyword in states && depth == 1 -> keyword
            else -> null
        }
    }

    private fun isName(index: Int): Boolean = tokens.getOrNull(index)?.value?.matches(identifier) == true

    private fun erase(
        start: Int,
        clause: String,
    ): Int {
        var end =
            when (clause) {
                "USING INDEX" -> start + USING_INDEX_SIZE
                "TABLESPACE" -> start + 2
                else -> start + 1
            }
        if (clause == "USING INDEX" && word(end) == "." && isName(end + 1)) end += 2
        for (index in start until end) {
            for (offset in tokens[index].range) {
                if (source[offset] != '\n' && source[offset] != '\r') source[offset] = ' '
            }
        }
        return end
    }

    private companion object {
        const val USING_INDEX_SIZE = 3
        val createKinds = setOf("TABLE", "INDEX", "UNIQUE", "TEMPORARY", "GLOBAL")
        val namePrefixes = setOf("(", ",", ".", "CONSTRAINT", "DEFAULT", "TABLE", "INDEX", "ON", "REFERENCES")
        val states = setOf("ENABLE", "DISABLE", "VALIDATE", "NOVALIDATE", "RELY", "NORELY")
        val logging = setOf("LOGGING", "NOLOGGING")
        val identifier = Regex("""[\p{L}_$#][\p{L}\d_$#]*|"(?:""|[^"])*+"|`[^`]*`""")

        val tableName =
            Regex(
                """(?i)^(?:CREATE|ALTER|COMMENT ON)\s+TABLE\s+(?:IF NOT EXISTS\s+)?""" +
                    """((?:${identifier.pattern})(?:\s*\.\s*(?:${identifier.pattern}))*)""",
            )

        // Match a PostgreSQL dollar quote through its closing delimiter with the same tag.
        const val DOLLAR_QUOTE = """(?<tag>\$(?:[a-zA-Z_]\w*)?\$)[\s\S]*?\k<tag>"""

        // Group 1 is trivia. Each quoted value is a single opaque token, including doubled quotes.
        val token =
            Regex(
                """(--[^\r\n]*|/\*[\s\S]*?\*/)|'(?:''|[^'])*+'|$DOLLAR_QUOTE|""" +
                    identifier.pattern + """|\d+|\S""",
            )
    }
}
