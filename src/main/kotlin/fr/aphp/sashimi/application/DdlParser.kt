package fr.aphp.sashimi.application

import fr.aphp.sashimi.domain.sql.SqlTable

/** Driven port: reads the SQL Tables a DDL script describes. */
interface DdlParser {
    /**
     * Returns the tables of every statement that could be parsed. [dialectName] is
     * case-insensitive, and an unknown name falls back to `DEFAULT` with a warning.
     */
    fun parseWithDiagnostics(
        sql: String,
        dialectName: String = "DEFAULT",
    ): ParseResult
}

/** [skippedTables] names the tables whose `CREATE TABLE` was rejected: they must not get a stub. */
data class ParseResult(
    val tables: List<SqlTable>,
    val hasSkippedStatements: Boolean,
    val skippedTables: Set<String> = emptySet(),
)
