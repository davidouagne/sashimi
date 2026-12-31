package fr.aphp.sashimi.adapter.jooq

/** A keyword after one of these continues a list instead of starting a statement. */
internal val listStarts = setOf(",", "(", "GRANT", "REVOKE")

/** Inside a kept statement, a keyword after one of these is a name or an option. */
private val continuations = listStarts + setOf(".", "TABLE", "COLUMN", "ON", "ONLY", "EXISTS", "WITH")
private val querySources = setOf("SELECT", "WITH", "TABLE", "VALUES", "EXECUTE")

/** Client commands that end with their line. The text of the first group is free, so its quotes mean nothing. */
private val clientMessages = setOf("PROMPT", "REM", "REMARK")
private val clientCommands = clientMessages + setOf("SET", "SPOOL", "WHENEVER", "DEFINE", "UNDEFINE")

/**
 * Index where the next statement starts, or null. Semicolons are not enough to find it: client commands
 * have none, and neither do DBMS_METADATA exports by default. Without this, a dropped statement could
 * silently take a table with it.
 */
internal fun List<MatchResult>.nextStatement(sql: CharSequence): Int? {
    // Free text, a view or a routine may hold anything, so a statement must start on its own line there.
    val anywhere = statementKind() == StatementKind.Kept || createsSchema()
    var depth = 0
    return indices.firstOrNull { index ->
        val word = word(index)
        if (word == "(") depth++
        if (word == ")") depth--
        val possible = if (anywhere) depth == 0 else startsLine(index, sql)
        val excluded = if (anywhere) continuations else listStarts
        index > 0 && possible && word(index - 1) !in excluded && startsStatement(index)
    }
}

/** True for the first words of a CREATE, ALTER TABLE, COMMENT ON, GRANT or REVOKE at [index]. */
internal fun List<MatchResult>.startsStatement(index: Int): Boolean =
    when (word(index)) {
        "GRANT", "REVOKE" -> true
        "COMMENT" -> word(index + 1) == "ON"
        "ALTER" -> word(index + 1) == "TABLE"
        // CREATE ON SCHEMA is an event of an Oracle trigger.
        "CREATE" -> word(index + 1) != "ON" && subList(index, size).createsKnownObject()
        else -> false
    }

private fun List<MatchResult>.createsKnownObject(): Boolean =
    createTableStart() != null || createsUniqueIndex() || createdObjectIndex() != null

private fun List<MatchResult>.createsSchema(): Boolean {
    val created = if (word(0) == "CREATE") createdObjectIndex() else null
    return created != null && word(created) == "SCHEMA"
}

/** True when [message] opens a line of free text after these tokens, and not a column named REM. */
internal fun List<MatchResult>.endsBeforeMessage(
    message: MatchResult,
    sql: CharSequence,
): Boolean =
    message.value.uppercase() in clientMessages &&
        sql.isLineStart(message.range.first) &&
        (isEmpty() || word(0) in clientCommands || isComplete())

private fun List<MatchResult>.isComplete(): Boolean =
    statementKind() == StatementKind.Kept &&
        word(lastIndex) !in continuations &&
        count { it.value == "(" } == count { it.value == ")" }

private fun List<MatchResult>.startsLine(
    index: Int,
    sql: CharSequence,
): Boolean = sql.isLineStart(this[index].range.first)

private fun CharSequence.isLineStart(offset: Int): Boolean {
    val before = (offset - 1 downTo 0).firstOrNull { this[it] == '\n' || !this[it].isWhitespace() }
    return before == null || this[before] == '\n'
}

/** True for `CREATE TABLE name … [AS] SELECT`; `STORE AS (…)` is a storage clause. */
internal fun List<MatchResult>.selectsRows(start: Int): Boolean {
    var depth = 0
    val decisive =
        (start until size).firstOrNull { index ->
            val word = word(index)
            if (word == "(") depth++
            if (word == ")") depth--
            val query = if (word(index + 1) == "(") index + 2 else index + 1
            val isQuery = word == "SELECT" || word == "AS" && word(query) in querySources
            // The query of an INSERT or of an unterminated table's neighbour is not this table's.
            depth == 0 && (isQuery || word == "INSERT" || index > start && startsStatement(index))
        }
    return decisive != null && word(decisive) in setOf("SELECT", "AS")
}
