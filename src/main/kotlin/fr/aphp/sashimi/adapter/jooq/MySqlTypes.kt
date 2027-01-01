package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.sql.SqlUniqueKey
import org.jooq.DataType
import org.jooq.Field
import org.jooq.impl.SQLDataType

private val signs = setOf("SIGNED", "UNSIGNED", "ZEROFILL")

/** Integers whose unsigned values exceed the 32 signed bits of their type. jOOQ must read them as unsigned. */
private val int32Types = setOf("INT", "INTEGER", "INT4")
private val int64Types = setOf("BIGINT", "INT8")
private val int24Types = setOf("MEDIUMINT", "MIDDLEINT", "INT3")
private val integerTypes = int24Types + int32Types + int64Types + setOf("TINYINT", "INT1", "SMALLINT", "INT2")
private val floatTypes = setOf("FLOAT", "FLOAT4", "FLOAT8", "DOUBLE", "REAL")
private val numberTypes =
    integerTypes + floatTypes + setOf("DECIMAL", "DEC", "FIXED", "NUMERIC")

/** Integers of 64 bits whose unsigned values have 20 digits. */
private const val UNSIGNED_INT64 = "NUMERIC(20)"

/** Types that only MySQL has, so that they are read in the same way without `MYSQL`. FLOAT4 needs no change. */
internal val ownMySqlTypes = int24Types + setOf("INT1", "FIXED", "ENUM", "SET")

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
        // jOOQ measures a SET by its longest member, although a value can hold several.
        "SET" -> listOf(TypeChange(first(), replacement("TEXT"), "allowed values of column $column are"))
        "ENUM" -> listOf(TypeChange(first(), lost = "allowed values of column $column are"))
        // BLOB(100) is the smallest type that holds 100 bytes: it may hold more.
        "BLOB" -> drop(1).map { it.blanked() }
        in numberTypes -> displayWidth().map { it.blanked() } + signChanges(column) + listOfNotNull(lostDigits(column))
        else -> emptyList()
    }

/** FLOAT(7,4): jOOQ reads the type without its numbers. */
private fun List<MatchResult>.lostDigits(column: String): TypeChange? {
    val hasDigits = word(0) in floatTypes && any { it.value == "," }
    return if (hasDigits) TypeChange(first { it.value == "(" }, lost = "precision of column $column is") else null
}

private fun List<MatchResult>.displayWidth() = if (word(0) in integerTypes) subList(1, groupEnd(1)) else emptyList()

private fun List<MatchResult>.signChanges(column: String): List<TypeChange> {
    val options = filter { it.value.uppercase() in signs }
    // ZEROFILL implies UNSIGNED.
    val unsigned = options.firstOrNull { it.value.uppercase() != "SIGNED" }
    val changes = options.map { option -> signChange(option, isUnsigned = option === unsigned, column) }
    // This comes last, to write over the blanks.
    return changes + listOfNotNull(readableName(isUnsigned = unsigned != null)?.let { TypeChange(first(), it) })
}

/** What to write in place of a number type that jOOQ rejects or reads with the wrong precision, see TypeFacts. */
private fun List<MatchResult>.readableName(isUnsigned: Boolean): String? {
    val name =
        when (word(0)) {
            in int24Types -> if (isUnsigned) "UINT3" else "INT3"
            // INT8 UNSIGNED is too short for BIGINT UNSIGNED.
            in int64Types -> if (isUnsigned) UNSIGNED_INT64 else null
            "FIXED" -> "DEC"
            else -> null
        }
    return name?.padEnd(first().value.length)
}

private fun List<MatchResult>.signChange(
    option: MatchResult,
    isUnsigned: Boolean,
    column: String,
): TypeChange {
    val ignored = "ZEROFILL".takeIf { option.value.uppercase() == it }
    if (!isUnsigned) return option.blanked(ignored)
    val text = if (word(0) in int32Types) "UNSIGNED" else " ".repeat(option.value.length)
    return TypeChange(option, text, "UNSIGNED of column $column is", ignored)
}

private fun MatchResult.blanked(ignored: String? = null) = TypeChange(this, " ".repeat(value.length), ignored = ignored)
