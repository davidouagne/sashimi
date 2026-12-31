package fr.aphp.sashimi.adapter.jooq

import org.jooq.SQLDialect

/**
 * Splits scripts outside quoted values and comments, keeps the statements that carry Data Knowledge
 * (ADR-0008) and identifies targets for diagnostics.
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

    /** Data Knowledge that no kept statement carries, and where it was. */
    data class Loss(
        val offset: Int,
        val kind: StatementKind.Lost,
    )

    val statements = mutableListOf<Statement>()
    val losses = mutableListOf<Loss>()

    /** Labels of the statements dropped because they carry no Data Knowledge. */
    val discarded = sortedSetOf<String>()

    /** Offsets of the dropped statements that may have taken a table with them. */
    val suspects = mutableListOf<Int>()
    val ignored = sortedSetOf<String>()
    private var insideBlock = false
    private val source = StringBuilder(originalSql)
    private val tokens = mutableListOf<MatchResult>()

    init {
        val token =
            when (dialect) {
                SQLDialect.MYSQL -> mysqlToken
                SQLDialect.DEFAULT -> oracleToken
                else -> standardToken
            }
        var next = token.find(originalSql)
        while (next != null) {
            val match = next
            next = match.next()
            when {
                match.groups["separator"] != null -> {
                    endStatement()
                    if (match.value != ";") insideBlock = false
                }

                // MySQL's pattern has no such group.
                dialect != SQLDialect.MYSQL && match.groups["copy"] != null -> {
                    endStatement()
                    insideBlock = false
                    discarded.add("COPY")
                }

                dialect == SQLDialect.DEFAULT && tokens.endsBeforeMessage(match, originalSql) -> {
                    endStatement()
                    val lineEnd = originalSql.indexOf('\n', match.range.first)
                    next = if (lineEnd < 0) null else token.find(originalSql, lineEnd)
                }

                match.groups["comment"] == null -> {
                    if (dialect == SQLDialect.MYSQL) source.normalizeMySqlEscapes(match)
                    tokens.add(match)
                }
            }
        }
        endStatement()
    }

    /** Sorts the scanned tokens, which may hold several statements when some have no terminator. */
    private fun endStatement() {
        while (tokens.isNotEmpty()) {
            val remainder = tokens.subList(tokens.nextStatement(originalSql) ?: tokens.size, tokens.size)
            val following = remainder.toList()
            remainder.clear()
            val kind = tokens.statementKind()
            if (kind == StatementKind.Kept) {
                insideBlock = false
                cleanStatement()
            } else {
                drop(tokens, kind)
            }
            tokens.clear()
            tokens.addAll(following)
        }
    }

    private fun drop(
        statement: List<MatchResult>,
        kind: StatementKind,
    ) {
        // The semicolons of a PL/SQL body split it into fragments that belong to the unit already reported.
        if (insideBlock && !statement.endsBlock()) return
        insideBlock = statement.opensBlock()
        val start = statement.first().range.first
        if (!insideBlock && statement.hidesTable()) suspects.add(start)
        when (kind) {
            is StatementKind.Discarded -> discarded.add(kind.label)
            is StatementKind.Lost -> losses.add(Loss(start, kind))
            StatementKind.Covered, StatementKind.Kept -> Unit
        }
    }

    private fun cleanStatement() {
        val start = tokens.first().range.first
        val end = tokens.last().range.last + 1
        if (word(0) == "CREATE") removeClauses()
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
            val firstAction = actions.take(1).ifEmpty { null }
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
            } else {
                firstAction?.discardedAction()?.let { discarded.add(it.label) }
            }
        } else if (!alterTable) {
            addStatement(source.substring(start, end), tokens)
        }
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
                tokens.createsUniqueIndex() -> tokens.indexOfFirst { it.value.equals("ON", ignoreCase = true) } + 1
                else -> 0
            }
        val name = if (word(start - 1) == "TABLE") tokens.skipTableModifiers(start, word(0) == "ALTER") else start
        if (start == 0 || !tokens.isName(name)) return null
        val end = tokens.nameEnd(name)
        val parts = tokens.subList(name, end).joinToString("") { it.value }
        return TargetTable(if (columnComment) parts.substringBeforeLast('.') else parts, end)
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
            depth == 0 && keyword == "TABLESPACE" && tokens.isName(i + 1) -> Clause(keyword, tokens.nameEnd(i + 1))
            tokens.createsUniqueIndex() -> null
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

    private fun erase(
        start: Int,
        end: Int,
    ) {
        for (index in start until end) {
            source.blankRange(tokens[index].range)
        }
    }

    private companion object {
        val namePrefixes = setOf("(", ",", ".", "CONSTRAINT", "DEFAULT", "TABLE", "ON", "REFERENCES")
        val states = setOf("ENABLE", "DISABLE", "VALIDATE", "NOVALIDATE", "RELY", "NORELY")
        val indexBoundaries = states + constraintStarts + setOf(",", ")", "CONSTRAINT", "REFERENCES", "NOT", "NULL")
        val logging = setOf("LOGGING", "NOLOGGING")

        // Oracle's alternative quoting allows apostrophes inside paired or custom delimiters.
        const val ORACLE_QUOTE =
            """(?is:n?q'(?:\[.*?\]'|\(.*?\)'|\{.*?\}'|<.*?>'|(?<delimiter>[^\s]).*?\k<delimiter>'))"""

        // Match a PostgreSQL dollar quote through its closing delimiter with the same tag.
        const val DOLLAR_QUOTE = """(?<tag>\$(?:[a-zA-Z_]\w*)?\$)[\s\S]*?\k<tag>"""

        // Backslash escapes and hash comments are specific to MySQL.
        // A byte order mark or a no-break space around statements is blank too.
        const val COMMENTS = """--[^\r\n]*|/\*[\s\S]*?\*/|[\uFEFF\u00A0]+"""
        const val MYSQL_STRING = """'(?:\\[\s\S]|''|[^'\\])*+'|"(?:\\[\s\S]|""|[^"\\])*+""""
        val tail = identifier.pattern + """|\d+|\S"""

        // pg_dump writes psql commands on their own lines, and table rows up to a line holding only \.
        const val PSQL_COMMAND = """(?m:^\\[^\r\n]*)"""
        const val COPY_ROWS = """(?<copy>(?im:^COPY\s[^;]*\sFROM\s+stdin\b[^;]*;)[\s\S]*?(?m:^\\\.\h*$))"""

        // PostgreSQL strings with backslash escapes.
        const val ESCAPE_STRING = """[eE]'(?:\\[\s\S]|''|[^'\\])*+'"""
        const val OUTSIDE_STATEMENTS = """(?<comment>$COMMENTS|$PSQL_COMMAND)|$COPY_ROWS"""
        val standard = """$OUTSIDE_STATEMENTS|$ORACLE_QUOTE|$ESCAPE_STRING|'(?:''|[^'])*+'|$DOLLAR_QUOTE|$tail"""
        val standardToken = Regex("""(?<separator>;)|$standard""")
        val oracleToken = Regex("""(?m)(?<separator>;|^\h*/\h*$)|$standard""")
        val mysqlToken = Regex("""(?<separator>;)|(?<comment>$COMMENTS|#[^\r\n]*)|$MYSQL_STRING|$tail""")
    }
}

private fun List<MatchResult>.createKind(): DdlScript.CreateKind? =
    when {
        createTableStart() != null -> DdlScript.CreateKind.TABLE
        createsUniqueIndex() -> DdlScript.CreateKind.INDEX
        else -> null
    }

internal const val TARGET_AFTER_THREE_KEYWORDS = 3

private val constraintStarts = setOf("PRIMARY", "UNIQUE", "FOREIGN", "CHECK")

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
