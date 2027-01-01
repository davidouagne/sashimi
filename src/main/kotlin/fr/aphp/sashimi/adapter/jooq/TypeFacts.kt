package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.sql.SourceDialect
import org.jooq.DataType

/** What a type says about the values of a column. SqlTypeCatalogTest holds the expected facts of each type. */
internal class TypeFacts(
    val name: String,
    val precision: Int,
    val length: Int,
)

/** The facts of this type in [dialect]. jOOQ ignores the dialect: it gives an Oracle INTEGER 10 digits, not 38. */
internal fun DataType<*>.factsIn(dialect: SourceDialect): TypeFacts {
    val type = typeName.uppercase()
    val isOracle = dialect == SourceDialect.ORACLE
    return when {
        isOracle && type in oracleIntegers -> TypeFacts("NUMERIC", ORACLE_INTEGER_PRECISION, length = 0)
        isOracle && type == "RAW" -> TypeFacts("VARBINARY", precision(), length())
        // Without Oracle, RAW(16) is taken for a UUID. No other length can be one.
        type == "RAW" && length() !in setOf(0, UUID_BYTES) -> TypeFacts("VARBINARY", precision(), length())
        type in smallIntegers -> smallIntegers.getValue(type)
        else -> TypeFacts(if (type == "FLOAT4") "REAL" else type, precisionIn(dialect), lengthIn(dialect))
    }
}

/** Oracle stores them as NUMBER(38). */
private val oracleIntegers = setOf("INTEGER", "SMALLINT")
private const val ORACLE_INTEGER_PRECISION = 38
private const val UUID_BYTES = 16

/** Names that jOOQ does not know. MySqlTypes writes the last two in place of a MEDIUMINT, signed or not. */
private val smallIntegers =
    mapOf(
        "INT1" to TypeFacts("TINYINT", precision = 3, length = 0),
        "INT3" to TypeFacts("INTEGER", precision = 7, length = 0),
        "UINT3" to TypeFacts("INTEGER", precision = 8, length = 0),
    )

private const val UNSIGNED_BIGINT_PRECISION = 20
private const val MYSQL_DECIMAL_PRECISION = 10

private fun DataType<*>.precisionIn(dialect: SourceDialect): Int {
    val type = typeName.uppercase()
    val isMySqlDecimal = dialect == SourceDialect.MYSQL && type in setOf("DECIMAL", "NUMERIC")
    return when {
        type == "BIGINT UNSIGNED" -> UNSIGNED_BIGINT_PRECISION
        isMySqlDecimal && precision() == 0 -> MYSQL_DECIMAL_PRECISION
        else -> precision()
    }
}

/** Types whose number in parentheses is a length. For others, such as VECTOR(3), it means something else. */
private val measuredTypes =
    setOf(
        "BINARY",
        "BIT",
        "BLOB",
        "BPCHAR",
        "CHAR",
        "CLOB",
        "NCHAR",
        "NCLOB",
        "NVARCHAR",
        "RAW",
        "UROWID",
        "VARBINARY",
        "VARBIT",
        "VARCHAR",
        "YEAR",
        // jOOQ gives an ENUM no name, and the length of its longest value.
        "",
    )

/** Types whose length is 1 when they have none. Oracle has no BIT or BINARY. */
private val singleTypes = setOf("BINARY", "BIT", "CHAR", "NCHAR")

private fun DataType<*>.lengthIn(dialect: SourceDialect): Int {
    val type = typeName.uppercase()
    val isSingle = type in singleTypes && (dialect != SourceDialect.ORACLE || type.endsWith("CHAR"))
    return when {
        type !in measuredTypes -> 0
        isSingle && length() == 0 -> 1
        else -> length()
    }
}
