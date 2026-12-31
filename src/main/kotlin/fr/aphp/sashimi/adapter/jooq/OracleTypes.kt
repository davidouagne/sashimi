package fr.aphp.sashimi.adapter.jooq

/** Oracle and standard types that jOOQ reads with the right meaning, although it has no Oracle parser. */
private val readableTypes =
    setOf(
        "BIGINT",
        "BINARY",
        "BINARY_DOUBLE",
        "BINARY_FLOAT",
        "BLOB",
        "BOOL",
        "BOOLEAN",
        "CHAR",
        "CHARACTER",
        "CLOB",
        "DATE",
        "DEC",
        "DECIMAL",
        "DOUBLE",
        "FLOAT",
        "INT",
        "INTEGER",
        "INTERVAL",
        "JSON",
        "NATIONAL",
        "NCHAR",
        "NCLOB",
        "NUMBER",
        "NUMERIC",
        "NVARCHAR2",
        "RAW",
        "REAL",
        "SMALLINT",
        "TIME",
        "TIMESTAMP",
        "VARBINARY",
        "VARCHAR",
        "VARCHAR2",
    )

/**
 * A change to make at [start] so that jOOQ reads a type: the [text] to write there, if any, and what it [lost].
 * [text] never exceeds the type it replaces, so offsets are kept.
 */
internal class TypeChange(
    val start: MatchResult,
    val text: String? = null,
    val lost: String? = null,
)

/** What turns the Oracle type held by these tokens into a standard one. A type jOOQ reads needs no text. */
internal fun List<MatchResult>.oracleTypeChanges(column: String): List<TypeChange> =
    when {
        // A virtual column may have no type, and jOOQ rejects what is not a name.
        !isName(0) -> emptyList()
        word(0) == "LONG" && word(1) == "RAW" -> listOf(TypeChange(first(), text = replacement("BLOB")))
        word(0) !in readableTypes || word(1) == "." -> listOf(unknownType(column))
        else -> indices.mapNotNull { lostSemantics(it, column) }
    }

private fun List<MatchResult>.unknownType(column: String): TypeChange {
    val name = subList(0, nameEnd(0)).joinToString("") { it.value }
    return TypeChange(first(), replacement("CLOB"), "type $name of column $column is")
}

/** [type] padded over these tokens, or null if they are too short. The mapper reads such short names as text. */
private fun List<MatchResult>.replacement(type: String): String? {
    val length = last().range.last + 1 - first().range.first
    return type.padEnd(length).takeIf { it.length == length }
}

private fun List<MatchResult>.lostSemantics(
    index: Int,
    column: String,
): TypeChange? {
    val word = word(index)
    return when {
        // jOOQ reads FLOAT(126) and INTERVAL DAY(2) TO SECOND(6) without their numbers.
        word(0) in setOf("FLOAT", "INTERVAL") && index == indexOfFirst { it.value == "(" } ->
            TypeChange(this[index], lost = "precision of column $column is")
        word == "LOCAL" -> TypeChange(this[index], " ".repeat(word.length), "LOCAL time zone of column $column is")
        // VARCHAR2(10 BYTE): jOOQ reads the length and skips its unit.
        index > 1 && word in setOf("BYTE", "CHAR") && word(index - 2) == "(" ->
            TypeChange(this[index], lost = "$word length semantics of column $column are")
        else -> null
    }
}

/** RAW is accepted by jOOQ, but its standard name is too long to be written in its place. */
internal fun String.standardTypeName(): String = if (this == "RAW") "VARBINARY" else this
