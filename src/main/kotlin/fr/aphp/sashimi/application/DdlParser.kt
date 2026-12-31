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

/**
 * [hasSkippedStatements] is true when a statement carrying Data Knowledge could not be parsed.
 * [skippedTables] names the tables and views the script creates but that are missing from [tables]:
 * they must not get a stub.
 */
data class ParseResult(
    val tables: List<SqlTable>,
    val hasSkippedStatements: Boolean,
    val skippedTables: Set<String> = emptySet(),
)
