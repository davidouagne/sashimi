package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.sql.SourceDialect
import org.jooq.SQLDialect

/**
 * Splits scripts outside quoted values and comments, keeps the statements that carry Data Knowledge
 * (ADR-0008) and identifies targets for diagnostics.
 * Blanks what it drops in place, so jOOQ offsets still refer to the original input.
 */
internal class DdlScript(
    private val originalSql: String,
    dialect: SQLDialect,
    val sourceDialect: SourceDialect,
    private val isReadableCheck: (String) -> Boolean,
) {
    /** What a kept statement brings to the tables. */
    enum class Role { TABLE, ADDITIONS, UNIQUE_INDEX, COMMENT, CONSTRAINT_COMMENT }

    /** [wholeColumns] are the columns that a unique index on an expression or on some rows also names. */
    data class Statement(
        val role: Role,
        val sql: String,
        val offset: Int,
        val table: String?,
        val checkSources: List<CheckSource> = emptyList(),
        private val prefixDelta: Int = 0,
        val commentTarget: String? = null,
        val constraintOffsets: Map<String, List<Int>> = emptyMap(),
        val addedColumns: List<AddedColumn> = emptyList(),
        val wholeColumns: List<String> = emptyList(),
    ) {
        fun sourceOffset(position: Int): Int = offset + (position - prefixDelta).coerceAtLeast(0)
    }

    /** Data Knowledge that Sashimi drops, and where it was. [table] names the table or view lost with it, if any. */
    data class Loss(
        val offset: Int,
        val message: String,
        val table: String? = null,
    )

    val statements = mutableListOf<Statement>()
    val losses = mutableListOf<Loss>()

    fun lose(
        offset: Int,
        message: String,
    ) {
        losses.add(Loss(offset, message))
    }

    /** Kinds of the statements, clauses and ALTER TABLE actions dropped because they carry no Data Knowledge. */
    val physicalDetails = sortedSetOf<String>()

    /** Offsets of the dropped statements that may have taken a table with them. */
    val suspects = mutableListOf<Int>()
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
                    physicalDetails.add("COPY")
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
            is StatementKind.Discarded -> physicalDetails.add(kind.label)
            is StatementKind.Lost -> losses.add(Loss(start, kind.message, kind.table))
            StatementKind.Covered, StatementKind.Kept -> Unit
        }
    }

    private fun cleanStatement() {
        val table = targetTable(tokens.createTableStart())
        when {
            word(0) == "ALTER" && word(1) == "TABLE" -> cleanAlterTable(table)
            tokens.createTableStart() != null -> cleanCreateTable(table)
            tokens.createsUniqueIndex() -> cleanUniqueIndex(table)
            word(2) == "CONSTRAINT" -> cleanComment(table, Role.CONSTRAINT_COMMENT)
            else -> cleanComment(table, Role.COMMENT)
        }
    }

    private fun cleanCreateTable(table: TargetTable?) {
        val start = tokens.first().range.first
        val opening = table?.end?.takeIf { word(it) == "(" }
        val closing = opening?.let(tokens::closingParenthesis)
        var kept: List<MatchResult> = tokens
        var end = tokens.last().range.last + 1
        // Without a column list, jOOQ gets the statement as it is.
        if (table != null && closing != null) {
            val elements = TableElements(table.name, sourceDialect, source, physicalDetails, losses)
            kept = elements.retainColumnList(tokens.subList(opening + 1, closing))
            elements.dropAttributes(tokens.subList(closing + 1, tokens.size))
            end = tokens[closing].range.last + 1
        }
        // jOOQ keeps no source positions, so CHECK conditions are read from the scanned tokens.
        // This may change the source, so it comes before the statement's text is taken from it.
        val checks = kept.captureChecks(originalSql, source, isReadableCheck)
        val columnList = if (closing != null) kept else emptyList()
        statements.add(
            Statement(
                role = Role.TABLE,
                sql = source.substring(start, end),
                offset = start,
                table = table?.name,
                checkSources = checks,
                constraintOffsets = columnList.constraintOffsets(),
            ),
        )
    }

    private fun cleanAlterTable(table: TargetTable?) {
        if (table == null) {
            lose(tokens.first().range.first, "ALTER TABLE $UNNAMED is not transcribed")
            return
        }
        // PostgreSQL's optional descendant marker: ALTER TABLE [ONLY] name [*].
        val body = tokens.drop(if (word(table.end) == "*") table.end + 1 else table.end)
        val actions = body.alterActions()
        for (action in actions.filter { it.addition == null }) {
            val label = action.physicalLabel
            if (label != null) {
                physicalDetails.add(label)
            } else {
                lose(action.offset, "ALTER TABLE ${table.name} ${action.description} is not transcribed")
            }
        }
        val additions = actions.mapNotNull { it.addition }
        if (additions.isEmpty()) return
        val elements = TableElements(table.name, sourceDialect, source, physicalDetails, losses)
        val kept = elements.retainAdditions(body, additions)
        val checks = kept.captureChecks(originalSql, source, isReadableCheck)
        val start = tokens.first().range.first
        val bodyStart = kept.first().range.first
        // jOOQ exposes columns and constraints only on CREATE TABLE, and requires at least one column.
        // TableDefinitions leaves out this first column.
        val prefix = "CREATE TABLE ${table.name} (x INT, "
        statements.add(
            Statement(
                role = Role.ADDITIONS,
                sql = prefix + source.substring(bodyStart, kept.last().range.last + 1) + ")",
                offset = start,
                table = table.name,
                checkSources = checks,
                constraintOffsets = kept.constraintOffsets(),
                addedColumns = actions.mapNotNull { it.column },
                prefixDelta = prefix.length - (bodyStart - start),
            ),
        )
    }

    /** Rewrites a unique index as the constraint it amounts to, so that jOOQ resolves its names in the same way. */
    private fun cleanUniqueIndex(table: TargetTable?) {
        val opening = table?.let { tokens.indexKeysStart(it.end) }
        val closing = opening?.let(tokens::closingParenthesis)
        // Without keys, jOOQ rejects the statement with its location.
        if (table == null || closing == null) return cleanComment(table, Role.UNIQUE_INDEX)
        val start = tokens.first().range.first
        val keys = tokens.subList(opening + 1, closing)
        val attributes = tokens.drop(closing + 1)
        val where = attributes.topLevel(0).firstOrNull { attributes.word(it) == "WHERE" }
        physicalDetails.addAll(tokens.subList(table.end, opening).clauseLabels())
        physicalDetails.addAll(attributes.take(where ?: attributes.size).clauseLabels())
        val name = tokens.indexName()?.let { "CONSTRAINT $it " }.orEmpty()
        val prefix = "CREATE TABLE ${table.name} (x INT, $name"
        val statement = Statement(Role.UNIQUE_INDEX, prefix, start, table.name)
        if (where == null && keys.areColumns()) {
            source.keepOnly(keys.columnTokens(), keys)
            val bodyStart = tokens[opening].range.first
            val body = "UNIQUE " + source.substring(bodyStart, tokens[closing].range.last + 1)
            val delta = prefix.length + "UNIQUE ".length - (bodyStart - start)
            statements.add(statement.copy(sql = "$prefix$body)", prefixDelta = delta))
        } else {
            val rows = where?.let { attributes.conditionText(originalSql, it, attributes.size) }
            val condition = rows?.let { " WHERE $it" }.orEmpty()
            val text = "UNIQUE (${tokens.conditionText(originalSql, opening, closing)})$condition"
            val sources = listOf(CheckSource(text, readable = false, isUniqueness = true))
            val sql = "${prefix}CHECK ($NEUTRAL_CONDITION))"
            statements.add(statement.copy(sql = sql, checkSources = sources, wholeColumns = keys.wholeColumns()))
        }
    }

    private fun cleanComment(
        table: TargetTable?,
        role: Role,
    ) {
        val start = tokens.first().range.first
        val end = tokens.last().range.last + 1
        val statement =
            Statement(
                role = role,
                sql = source.substring(start, end),
                offset = start,
                table = table?.name,
                commentTarget = tokens.commentTarget(originalSql),
            )
        if (role == Role.CONSTRAINT_COMMENT && table != null) {
            // jOOQ has no such statement. It reads the constraint as if it were a column of the table.
            val prefix = "COMMENT ON COLUMN ${table.name}.${tokens[TARGET_AFTER_THREE_KEYWORDS].value} "
            val textStart = tokens[table.end - 1].range.last + 1
            val delta = prefix.length - (textStart - start)
            statements.add(statement.copy(sql = prefix + source.substring(textStart, end), prefixDelta = delta))
        } else {
            statements.add(statement)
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
                // COMMENT ON CONSTRAINT name ON table.
                word(0) == "COMMENT" && word(2) == "CONSTRAINT" -> TARGET_AFTER_THREE_KEYWORDS + 2
                word(1) == "TABLE" -> 2
                tokens.createsUniqueIndex() -> tokens.indexOfFirst { it.value.equals("ON", ignoreCase = true) } + 1
                else -> 0
            }
        val hasModifiers = word(start - 1) in setOf("TABLE", "ON")
        val name = if (hasModifiers) tokens.skipTableModifiers(start, word(0) == "ALTER") else start
        if (start == 0 || !tokens.isName(name)) return null
        val end = tokens.nameEnd(name)
        val parts = tokens.subList(name, end).joinToString("") { it.value }
        return TargetTable(if (columnComment) parts.substringBeforeLast('.') else parts, end)
    }

    private fun word(index: Int): String? = tokens.word(index)

    private companion object {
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

/** Withdraws the losses within [column], once the whole column turns out to be lost or redundant. */
internal fun DdlScript.forgetLossesOf(column: AddedColumn) {
    losses.removeIf { it.offset in column.range }
}

internal const val TARGET_AFTER_THREE_KEYWORDS = 3

private val mysqlEscape = Regex("""\\[\s\S]""")

// jOOQ accepts doubled delimiters. Replace only the escape, preserving offsets and escaped backslashes.
private fun StringBuilder.normalizeMySqlEscapes(token: MatchResult) {
    val quote = token.value.first()
    if (quote != '\'' && quote != '"') return
    for (escape in mysqlEscape.findAll(token.value)) {
        if (escape.value.last() == quote) this[token.range.first + escape.range.first] = quote
    }
}
