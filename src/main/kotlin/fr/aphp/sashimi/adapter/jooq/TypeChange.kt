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
        SourceDialect.MYSQL -> standardTypeChanges(column) ?: mySqlTypeChanges(column)
        SourceDialect.DEFAULT -> {
            val isMySql = word(0) in ownMySqlTypes
            standardTypeChanges(column) ?: if (isMySql) mySqlTypeChanges(column) else emptyList()
        }
    }

/** The changes of a type that jOOQ rejects in every dialect, or null for any other type. */
private fun List<MatchResult>.standardTypeChanges(column: String): List<TypeChange>? {
    val name = if (isName(0)) word(nameEnd(0) - 1) else null
    return when {
        // jOOQ's free edition rejects them, even qualified: public.geometry(Point,4326).
        name == "GEOMETRY" || name == "GEOGRAPHY" -> listOf(unknownType(column))
        // NATIONAL VARCHAR(5) or NCHAR VARCHAR(5).
        word(1) == "VARCHAR" && word(0) != "LONG" -> listOf(TypeChange(first(), take(1).replacement("")))
        word(0) == "BIT" && word(1) == "VARYING" -> listOf(TypeChange(first(), take(2).replacement("VARBIT")))
        word(0) == "BINARY" && word(1) == "LARGE" -> listOf(TypeChange(first(), replacement("BLOB")))
        else -> null
    }
}
