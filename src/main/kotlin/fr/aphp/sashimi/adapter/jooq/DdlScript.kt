package fr.aphp.sashimi.adapter.jooq

import org.jooq.SQLDialect

/**
 * Splits scripts outside quoted values and comments and identifies targets for diagnostics.
 * Blank physical clauses in place so jOOQ offsets still refer to the original input.
 */
internal class DdlScript(
    private val originalSql: String,
    dialect: SQLDialect,
) {
    /** What a CREATE statement creates, for the two kinds whose trailing attributes can be recovered. */
    enum class CreateKind { TABLE, INDEX }

    data class Statement(
        val sql: String,
        val offset: Int,
        val table: String?,
        val checkSources: List<String>,
        private val alterPrefixDelta: Int? = null,
        val createKind: CreateKind? = null,
        val attributes: TrailingAttributes? = null,
        val commentTarget: String? = null,
    ) {
        val addsConstraints: Boolean get() = alterPrefixDelta != null
        val createTableName: String? get() = if (createKind == CreateKind.TABLE) table else null

        fun sourceOffset(position: Int): Int = offset + (position - (alterPrefixDelta ?: 0)).coerceAtLeast(0)
    }

    val statements = mutableListOf<Statement>()
    val ignored = sortedSetOf<String>()
    private val source = StringBuilder(originalSql)
    private val tokens = mutableListOf<MatchResult>()

    init {
        val token =
            when (dialect) {
                SQLDialect.MYSQL -> mysqlToken
                SQLDialect.DEFAULT -> oracleToken
                else -> standardToken
            }
        for (match in token.findAll(originalSql)) {
            when {
                match.groups["separator"] != null -> cleanStatement()
                match.groups["comment"] == null -> {
                    if (dialect == SQLDialect.MYSQL) source.normalizeMySqlEscapes(match)
                    tokens.add(match)
                }
            }
        }
        cleanStatement()
    }

    private fun cleanStatement() {
        if (tokens.isEmpty()) return
        val start = tokens.first().range.first
        val end = tokens.last().range.last + 1
        if (word(0) == "CREATE" && word(1) in createKinds) removeClauses()
        val alterTable = word(0) == "ALTER" && word(1) == "TABLE"
        val createTableStart = tokens.createTableStart()
        val table = targetTable(createTableStart)
        val createKind = tokens.createKind()
        val attributes = createKind?.let { tokens.trailingAttributes(table?.end, source) }

        // jOOQ keeps no source positions, so CHECK conditions are read from the scanned tokens.
        fun addStatement(
            text: String,
            scanned: List<MatchResult>,
            alterPrefixDelta: Int? = null,
        ) {
            val checks = scanned.extractCheckConditions(originalSql)
            statements.add(
                Statement(
                    sql = text,
                    offset = start,
                    table = table?.name,
                    checkSources = checks,
                    alterPrefixDelta = alterPrefixDelta,
                    createKind = createKind,
                    attributes = attributes,
                    commentTarget = tokens.commentTarget(originalSql),
                ),
            )
        }

        if (alterTable && table != null) {
            // PostgreSQL's optional descendant marker: ALTER TABLE [ONLY] name [*].
            val actionsStart = if (word(table.end) == "*") table.end + 1 else table.end
            val actions = tokens.subList(actionsStart, tokens.size)
            actions.retainConstraints(source)
            if (actions.isNotEmpty()) {
                val bodyStart = actions.first().range.first
                val bodyEnd = actions.last().range.last + 1
                removeClauses(initialDepth = 1)
                // jOOQ exposes constraints only on CREATE TABLE and requires at least one column.
                // TableDefinitions takes only constraints from this temporary declaration.
                val prefix = "CREATE TABLE ${table.name} (x INT, "
                val text = prefix + source.substring(bodyStart, bodyEnd) + ")"
                val delta = prefix.length - (bodyStart - start)
                addStatement(text, actions, alterPrefixDelta = delta)
            }
        } else if (!alterTable) {
            addStatement(source.substring(start, end), tokens)
        }
        tokens.clear()
    }

    private data class TargetTable(
        val name: String,
        val end: Int,
    )

    private fun targetTable(createTableStart: Int?): TargetTable? {
        val columnComment = word(0) == "COMMENT" && word(2) == "COLUMN"
        val start =
            when {
                createTableStart != null -> createTableStart
                columnComment || word(2) == "TABLE" -> TARGET_AFTER_THREE_KEYWORDS
                word(1) == "TABLE" -> 2
                word(1) in indexKinds -> tokens.indexOfFirst { it.value.equals("ON", ignoreCase = true) } + 1
                else -> 0
            }
        val name = if (word(start - 1) == "TABLE") tokens.skipTableModifiers(start, word(0) == "ALTER") else start
        if (start == 0 || !isName(name)) return null
        val end = nameEnd(name)
        val parts = tokens.subList(name, end).joinToString("") { it.value }
        return TargetTable(if (columnComment) parts.substringBeforeLast('.') else parts, end)
    }

    private fun nameEnd(start: Int): Int {
        var end = start + 1
        while (word(end) == "." && isName(end + 1)) end += 2
        return end
    }

    private fun removeClauses(initialDepth: Int = 0) {
        var depth = initialDepth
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

    private fun word(index: Int): String? = tokens.word(index)

    private data class Clause(
        val label: String,
        val end: Int,
    )

    private fun clauseAt(
        i: Int,
        depth: Int,
    ): Clause? {
        val keyword = tokens[i].value.uppercase()
        return when {
            depth > 1 || followsNamePrefix(i) -> null
            depth == 0 && keyword in logging -> Clause(keyword, i + 1)
            depth == 0 && keyword == "TABLESPACE" && isName(i + 1) -> Clause(keyword, nameEnd(i + 1))
            word(1) in indexKinds -> null
            keyword == "USING" && word(i + 1) == "INDEX" -> Clause("USING INDEX", indexSpecEnd(i + 2))
            keyword in states && depth == 1 -> Clause(keyword, i + 1)
            else -> null
        }
    }

    private fun followsNamePrefix(i: Int): Boolean {
        val previous = word(i - 1)
        return previous in namePrefixes || (previous == "INDEX" && word(i - 2) != "USING")
    }

    private fun indexSpecEnd(start: Int): Int {
        var index = start
        while (index < tokens.size && word(index) !in indexBoundaries) {
            if (word(index) == "(") index = tokens.closingParenthesis(index) ?: break
            index++
        }
        return index
    }

    private fun isName(index: Int): Boolean = tokens.getOrNull(index)?.value?.matches(identifier) == true

    private fun erase(
        start: Int,
        end: Int,
    ) {
        for (index in start until end) {
            source.blankRange(tokens[index].range)
        }
    }

    private companion object {
        val indexKinds = setOf("INDEX", "UNIQUE")
        val createKinds = indexKinds + setOf("TABLE", "TEMPORARY", "GLOBAL")
        val namePrefixes = setOf("(", ",", ".", "CONSTRAINT", "DEFAULT", "TABLE", "ON", "REFERENCES")
        val states = setOf("ENABLE", "DISABLE", "VALIDATE", "NOVALIDATE", "RELY", "NORELY")
        val indexBoundaries = states + constraintStarts + setOf(",", ")", "CONSTRAINT", "REFERENCES", "NOT", "NULL")
        val logging = setOf("LOGGING", "NOLOGGING")
        val identifier = Regex("""[\p{L}_$#][\p{L}\d_$#]*|"(?:""|[^"])*+"|`[^`]*`""")

        // Oracle's alternative quoting allows apostrophes inside paired or custom delimiters.
        const val ORACLE_QUOTE =
            """(?is:n?q'(?:\[.*?\]'|\(.*?\)'|\{.*?\}'|<.*?>'|(?<delimiter>[^\s]).*?\k<delimiter>'))"""

        // Match a PostgreSQL dollar quote through its closing delimiter with the same tag.
        const val DOLLAR_QUOTE = """(?<tag>\$(?:[a-zA-Z_]\w*)?\$)[\s\S]*?\k<tag>"""

        // Backslash escapes and hash comments are specific to MySQL.
        const val COMMENTS = """--[^\r\n]*|/\*[\s\S]*?\*/"""
        const val MYSQL_STRING = """'(?:\\[\s\S]|''|[^'\\])*+'|"(?:\\[\s\S]|""|[^"\\])*+""""
        val tail = identifier.pattern + """|\d+|\S"""
        val standard = """(?<comment>$COMMENTS)|$ORACLE_QUOTE|'(?:''|[^'])*+'|$DOLLAR_QUOTE|$tail"""
        val standardToken = Regex("""(?<separator>;)|$standard""")
        val oracleToken = Regex("""(?m)(?<separator>;|^\h*/\h*$)|$standard""")
        val mysqlToken = Regex("""(?<separator>;)|(?<comment>$COMMENTS|#[^\r\n]*)|$MYSQL_STRING|$tail""")
    }
}

private fun List<MatchResult>.word(index: Int): String? = getOrNull(index)?.value?.uppercase()

private fun List<MatchResult>.createKind(): DdlScript.CreateKind? =
    when {
        createTableStart() != null -> DdlScript.CreateKind.TABLE
        word(0) == "CREATE" && (word(1) == "INDEX" || word(1) == "UNIQUE" && word(2) == "INDEX") ->
            DdlScript.CreateKind.INDEX
        else -> null
    }

internal const val TARGET_AFTER_THREE_KEYWORDS = 3

private val constraintStarts = setOf("PRIMARY", "UNIQUE", "FOREIGN", "CHECK")
private val tableModifiers = setOf("GLOBAL", "LOCAL", "PRIVATE", "TEMPORARY", "TEMP", "UNLOGGED")

// Index that is never a token, so isName() rejects it.
private const val NO_TARGET = -1

private fun List<MatchResult>.skipTableModifiers(
    start: Int,
    inAlter: Boolean,
): Int {
    var index = start
    if (getOrNull(index)?.value.equals("IF", ignoreCase = true)) {
        index++
        val notExists = getOrNull(index)?.value.equals("NOT", ignoreCase = true)
        if (notExists) index++
        if (!getOrNull(index)?.value.equals("EXISTS", ignoreCase = true)) return start
        index++
        // IF NOT EXISTS is a CREATE condition: an ALTER carrying it is not valid SQL and has no target.
        if (notExists && inAlter) index = NO_TARGET
    }
    if (getOrNull(index)?.value.equals("ONLY", ignoreCase = true)) index++
    return index
}

/** Index of the table name in `CREATE [OR REPLACE] [modifiers] TABLE name`, or null for any other statement. */
private fun List<MatchResult>.createTableStart(): Int? {
    if (word(0) != "CREATE") return null
    var index = 1
    if (word(index) == "OR" && word(index + 1) == "REPLACE") index += 2
    while (word(index) in tableModifiers) index++
    return if (word(index) == "TABLE") index + 1 else null
}

private fun StringBuilder.blankRange(range: IntRange) {
    for (offset in range) {
        if (this[offset] != '\n' && this[offset] != '\r') this[offset] = ' '
    }
}

private fun MutableList<MatchResult>.retainConstraints(source: StringBuilder) {
    val additions = constraintAdditions()
    // Keep source offsets stable when dropping ADD keywords, grouping parentheses or unrelated actions.
    val separators = asSequence().filter { it.value == "," }.iterator()
    val retained = mutableListOf<MatchResult>()
    for (addition in additions) {
        if (retained.isNotEmpty()) {
            val gapStart = retained.last().range.last + 1
            // Additions follow source order, so the shared iterator only ever moves forward.
            val comma = separators.asSequence().first { it.range.first >= gapStart }
            source.blankRange(gapStart until comma.range.first)
            source.blankRange(comma.range.last + 1 until addition.first().range.first)
            // USING INDEX must stop at this separator even after ADD has been removed.
            retained.add(comma)
        }
        retained.addAll(addition)
    }
    clear()
    addAll(retained)
}

private fun List<MatchResult>.constraintAdditions(): List<List<MatchResult>> =
    commaSeparated()
        .filter { it.first().value.equals("ADD", ignoreCase = true) }
        .flatMap { action ->
            val body = action.drop(1)
            if (body.firstOrNull()?.value == "(" && body.last().value == ")") {
                body.subList(1, body.lastIndex).commaSeparated()
            } else {
                listOf(body)
            }
        }.mapNotNull { it.constraintElement() }

private fun List<MatchResult>.constraintElement(): List<MatchResult>? =
    when {
        firstOrNull()?.value?.uppercase() in constraintStarts -> this
        !firstOrNull()?.value.equals("CONSTRAINT", ignoreCase = true) -> null
        // A name may itself be a constraint keyword (CONSTRAINT primary PRIMARY KEY), so check the named form first.
        getOrNull(2)?.value?.uppercase() in constraintStarts -> this
        // MySQL permits CONSTRAINT without a symbol. Pass the unnamed form to jOOQ.
        getOrNull(1)?.value?.uppercase() in constraintStarts -> drop(1)
        else -> null
    }

// Quoted values are already single tokens. Commas in keys and CHECK expressions stay inside parentheses.
private fun List<MatchResult>.commaSeparated(): List<List<MatchResult>> {
    val parts = mutableListOf<List<MatchResult>>()
    var depth = 0
    var start = 0
    for ((index, token) in withIndex()) {
        when {
            token.value == "(" -> depth++
            token.value == ")" -> depth--
            token.value == "," && depth == 0 -> {
                parts.add(subList(start, index).toList())
                start = index + 1
            }
        }
    }
    if (start < size) parts.add(drop(start))
    return parts.filter { it.isNotEmpty() }
}

private val mysqlEscape = Regex("""\\[\s\S]""")

// jOOQ accepts doubled delimiters. Replace only the escape, preserving offsets and escaped backslashes.
private fun StringBuilder.normalizeMySqlEscapes(token: MatchResult) {
    val quote = token.value.first()
    if (quote != '\'' && quote != '"') return
    for (escape in mysqlEscape.findAll(token.value)) {
        if (escape.value.last() == quote) this[token.range.first + escape.range.first] = quote
    }
}
