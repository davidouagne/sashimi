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
        statements.add(Statement(text, start, targetTable()))
        tokens.clear()
    }

    private fun targetTable(): String? {
        val columnComment = word(0) == "COMMENT" && word(2) == "COLUMN"
        val start =
            when {
                columnComment || word(2) == "TABLE" -> COMMENT_TARGET
                word(1) == "TABLE" -> 2
                word(1) in indexKinds -> tokens.indexOfFirst { it.value.equals("ON", ignoreCase = true) } + 1
                else -> 0
            }
        val name = if (word(start) == "IF") start + IF_NOT_EXISTS_SIZE else start
        if (start == 0 || !isName(name)) return null
        val parts = tokens.subList(name, nameEnd(name)).joinToString("") { it.value }
        return if (columnComment) parts.substringBeforeLast('.') else parts
    }

    private fun nameEnd(start: Int): Int {
        var end = start + 1
        while (word(end) == "." && isName(end + 1)) end += 2
        return end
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
                ignored.add(clause.label)
                erase(i, clause.end)
                i = clause.end
            }
        }
    }

    private fun word(index: Int): String? = tokens.getOrNull(index)?.value?.uppercase()

    private data class Clause(
        val label: String,
        val end: Int,
    )

    private fun clauseAt(
        i: Int,
        depth: Int,
    ): Clause? {
        val keyword = tokens[i].value.uppercase()
        val previous = word(i - 1)
        return when {
            depth > 1 || previous in namePrefixes -> null
            depth == 0 && keyword in logging -> Clause(keyword, i + 1)
            depth == 0 && keyword == "TABLESPACE" && isName(i + 1) -> Clause(keyword, nameEnd(i + 1))
            word(1) in indexKinds -> null
            keyword == "USING" && usingNamedIndex(i) -> Clause("USING INDEX", nameEnd(i + 2))
            keyword in states && depth == 1 -> Clause(keyword, i + 1)
            else -> null
        }
    }

    private fun usingNamedIndex(i: Int): Boolean = word(i + 1) == "INDEX" && isName(i + 2)

    private fun isName(index: Int): Boolean = tokens.getOrNull(index)?.value?.matches(identifier) == true

    private fun erase(
        start: Int,
        end: Int,
    ) {
        for (index in start until end) {
            for (offset in tokens[index].range) {
                if (source[offset] != '\n' && source[offset] != '\r') source[offset] = ' '
            }
        }
    }

    private companion object {
        const val COMMENT_TARGET = 3
        const val IF_NOT_EXISTS_SIZE = 3
        val indexKinds = setOf("INDEX", "UNIQUE")
        val createKinds = indexKinds + setOf("TABLE", "TEMPORARY", "GLOBAL")
        val namePrefixes = setOf("(", ",", ".", "CONSTRAINT", "DEFAULT", "TABLE", "INDEX", "ON", "REFERENCES")
        val states = setOf("ENABLE", "DISABLE", "VALIDATE", "NOVALIDATE", "RELY", "NORELY")
        val logging = setOf("LOGGING", "NOLOGGING")
        val identifier = Regex("""[\p{L}_$#][\p{L}\d_$#]*|"(?:""|[^"])*+"|`[^`]*`""")

        // Oracle's alternative quoting allows apostrophes inside paired or custom delimiters.
        const val ORACLE_QUOTE =
            """(?is:n?q'(?:\[.*?\]'|\(.*?\)'|\{.*?\}'|<.*?>'|(?<delimiter>[^\s]).*?\k<delimiter>'))"""

        // Match a PostgreSQL dollar quote through its closing delimiter with the same tag.
        const val DOLLAR_QUOTE = """(?<tag>\$(?:[a-zA-Z_]\w*)?\$)[\s\S]*?\k<tag>"""

        // Group 1 is trivia. Each quoted value is a single opaque token, including doubled quotes.
        val token =
            Regex(
                """(--[^\r\n]*|/\*[\s\S]*?\*/)|$ORACLE_QUOTE|'(?:''|[^'])*+'|$DOLLAR_QUOTE|""" +
                    identifier.pattern + """|\d+|\S""",
            )
    }
}
