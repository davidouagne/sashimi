package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.sql.SqlUniqueKey
import org.jooq.DataType
import org.jooq.Field
import org.jooq.impl.SQLDataType

private val signs = setOf("SIGNED", "UNSIGNED", "ZEROFILL")

/** Integers whose unsigned values exceed the 32 signed bits of their type. jOOQ must read them as unsigned. */
private val int32Types = setOf("INT", "INTEGER", "INT4")
private val integerTypes = int32Types + setOf("TINYINT", "SMALLINT", "INT2", "MEDIUMINT", "BIGINT", "INT8")
private val numberTypes =
    integerTypes + setOf("DECIMAL", "DEC", "NUMERIC", "FLOAT", "FLOAT8", "DOUBLE", "REAL")

/** What SERIAL stands for, besides a Unique Key. jOOQ reads it as an INT. */
internal val mySqlSerial: DataType<*> = SQLDataType.BIGINTUNSIGNED.notNull()

/** True for a SERIAL, the only identity that jOOQ sees: AUTO_INCREMENT is dropped before parsing. */
internal fun DataType<*>.isMySqlSerial(): Boolean = identity()

/** The Unique Keys of these SERIAL columns, except where a key on the same column already says so. */
internal fun List<Field<*>>.serialKeys(
    declaredKeys: List<SqlUniqueKey>,
    primaryKeyColumns: Set<String>,
): List<SqlUniqueKey> {
    val keys = declaredKeys.map { it.columns.toSet() } + listOf(primaryKeyColumns)
    return map { it.name }.filter { setOf(it) !in keys }.map { SqlUniqueKey(null, listOf(it)) }
}

/** Like [typeEnd], but after the sign options of a MySQL number, which may follow each other in any order. */
internal fun List<MatchResult>.mySqlTypeEnd(start: Int): Int {
    val end = typeEnd(start)
    if (end == start || word(start) !in numberTypes) return end
    return (end until size).firstOrNull { word(it) !in signs } ?: size
}

/**
 * What turns the MySQL type held by these tokens into one that jOOQ reads: it rejects most sign options,
 * and some display widths. An unsigned type never holds negative values, which Sashimi does not transcribe.
 */
internal fun List<MatchResult>.mySqlTypeChanges(column: String): List<TypeChange> =
    when (word(0)) {
        // See mySqlSerial for the type, and SqlTableParser for the Unique Key.
        "SERIAL" -> listOf(TypeChange(first(), lost = "IDENTITY and UNSIGNED of column $column are"))
        in numberTypes -> displayWidth().map { it.blanked() } + signChanges(column)
        else -> emptyList()
    }

private fun List<MatchResult>.displayWidth() = if (word(0) in integerTypes) subList(1, groupEnd(1)) else emptyList()

private fun List<MatchResult>.signChanges(column: String): List<TypeChange> {
    val options = filter { it.value.uppercase() in signs }
    // ZEROFILL implies UNSIGNED.
    val unsigned = options.firstOrNull { it.value.uppercase() != "SIGNED" }
    return options.map { option ->
        val ignored = "ZEROFILL".takeIf { option.value.uppercase() == it }
        if (option === unsigned) {
            val text = if (word(0) in int32Types) "UNSIGNED" else " ".repeat(option.value.length)
            TypeChange(option, text, "UNSIGNED of column $column is", ignored)
        } else {
            option.blanked(ignored)
        }
    }
}

private fun MatchResult.blanked(ignored: String? = null) = TypeChange(this, " ".repeat(value.length), ignored = ignored)
