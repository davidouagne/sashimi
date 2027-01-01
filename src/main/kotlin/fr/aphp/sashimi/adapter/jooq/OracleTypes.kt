package fr.aphp.sashimi.adapter.jooq

/** Oracle and standard types that jOOQ reads with the right meaning, although it has no Oracle parser. */
internal val readableTypes =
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

/** What turns the Oracle type held by these tokens into a standard one. A type jOOQ reads needs no text. */
internal fun List<MatchResult>.oracleTypeChanges(column: String): List<TypeChange> =
    when {
        // A virtual column may have no type, and jOOQ rejects what is not a name.
        !isName(0) -> emptyList()
        word(0) == "LONG" && word(1) == "RAW" -> listOf(TypeChange(first(), text = replacement("BLOB")))
        // Without a precision, they are NUMBER(38), like an INT, and not any NUMBER.
        size == 1 && word(0) in setOf("DEC", "DECIMAL", "NUMERIC") -> listOf(TypeChange(first(), replacement("INT")))
        word(0) !in readableTypes || word(1) == "." -> listOf(unknownType(column))
        else -> indices.mapNotNull { lostSemantics(it, column) }
    }

internal fun List<MatchResult>.unknownType(column: String): TypeChange {
    val name = subList(0, nameEnd(0)).joinToString("") { it.value }
    return TypeChange(first(), replacement("CLOB"), "type $name of column $column is")
}

/** [type] padded over these tokens, or null if they are too short. The mapper reads such short names as text. */
internal fun List<MatchResult>.replacement(type: String): String? {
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
