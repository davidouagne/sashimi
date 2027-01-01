package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.sql.SourceDialect

/**
 * A change to make at [start] so that jOOQ reads a type: the [text] to write there, if any, what it [lost],
 * and the Physical Detail that it [ignored].
 * [text] never exceeds the type it replaces, so offsets are kept.
 */
internal class TypeChange(
    val start: MatchResult,
    val text: String? = null,
    val lost: String? = null,
    val ignored: String? = null,
)

/** Index after the type that starts at [start], with the options that [dialect] allows after it. */
internal fun List<MatchResult>.typeEnd(
    start: Int,
    dialect: SourceDialect,
): Int = if (dialect == SourceDialect.MYSQL) mySqlTypeEnd(start) else typeEnd(start)

/** What turns the type held by these tokens into one that jOOQ reads with its meaning in [dialect]. */
internal fun List<MatchResult>.typeChanges(
    dialect: SourceDialect,
    column: String,
): List<TypeChange> =
    when (dialect) {
        SourceDialect.ORACLE -> oracleTypeChanges(column)
        SourceDialect.MYSQL -> mySqlTypeChanges(column)
        SourceDialect.DEFAULT -> emptyList()
    }
