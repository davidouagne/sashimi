package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.sql.SourceDialect
import fr.aphp.sashimi.domain.sql.columnsNeverNull
import org.jooq.Constraint
import org.jooq.Name
import org.jooq.TableField
import org.jooq.impl.QOM

/** A unique index on [table], and the [constraints] that it amounts to. */
internal class UniqueIndex(
    val table: Name,
    val offset: Int,
    val constraints: List<Constraint>,
    wholeColumns: List<String>,
) {
    /** True for an index on columns only. Another one is a CHECK that documents its uniqueness, see DdlScript. */
    val isKey = constraints.none { it is QOM.Check }

    /** The whole columns among its keys. */
    val columns = constraints.flatMap { it.localColumns() }.toSet() + wholeColumns

    /** True when [declaration] already has a UNIQUE of that name. */
    fun hasNameOfUniqueIn(declaration: QOM.CreateTable): Boolean {
        val uniques = declaration.`$tableElements`().filterIsInstance<QOM.UniqueKey>()
        val names = uniques.map { it.declaredName() }.filter { it.isNotBlank() }
        return isKey && constraints.any { it.declaredName() in names }
    }
}

/** The keys of [table], given all its unique indexes. One that is not transcribed makes no other redundant. */
internal fun List<UniqueIndex>.keysOf(
    table: QOM.CreateTable,
    dialect: SourceDialect,
): TableKeys {
    val transcribed =
        filter { it.isKey && table.columnNames().containsAll(it.columns) && !it.hasNameOfUniqueIn(table) }
    return TableKeys(table, transcribed.map { it.columns }, dialect)
}

/**
 * The keys of a [table] that can make a unique index redundant. [indexKeys] are the columns of its unique
 * indexes on columns, already placed or not, so that the order of the indexes does not matter.
 */
internal class TableKeys(
    table: QOM.CreateTable,
    indexKeys: List<Set<String>>,
    dialect: SourceDialect,
) {
    private val declared =
        table
            .`$tableElements`()
            .filterIsInstance<Constraint>()
            .filter { it is QOM.PrimaryKey || it is QOM.UniqueKey }
            .map { it.localColumns() }

    // A MySQL SERIAL column is a Unique Key, unless an index on it gives that key a name.
    private val serials = table.serialColumns(dialect).map { it.name }

    private val columns = table.columnNames()
    private val mandatory = table.mandatoryColumns() + serials
    private val pending = indexKeys + serials.map { setOf(it) }

    /**
     * True when a key already implies the uniqueness of [index]. A key with a nullable column does not,
     * unless it is on the same columns: it accepts rows that a wider index rejects.
     */
    fun imply(index: UniqueIndex): Boolean {
        // An index on an unknown column is a Knowledge Loss.
        if (index.isKey && !columns.containsAll(index.columns)) return false
        val isDeclared = index.isKey && index.columns in declared
        // Among indexes on the same columns, the first one is a key and the others are redundant.
        val others = if (index.isKey) pending - setOf(index.columns) else pending
        return isDeclared || (declared + others).any { mandatory.containsAll(it) && index.columns.containsAll(it) }
    }
}

/** The columns whose elements are mandatory in the Logical Model, except MySQL SERIAL ones. */
private fun QOM.CreateTable.mandatoryColumns(): Set<String> {
    val notNull = columns().filterNot { it.dataType.nullability().nullable() }.map { it.name }
    val primaryKey = `$tableElements`().filterIsInstance<QOM.PrimaryKey>().flatMap { it.localColumns() }
    return columnsNeverNull(notNull, notNullColumns(), primaryKey)
}

/** The columns that a CHECK of the form `column IS NOT NULL` makes mandatory. */
internal fun QOM.CreateTable.notNullColumns(): Set<String> =
    `$tableElements`()
        .filterIsInstance<QOM.Check>()
        .map { it.`$condition`() }
        .filterIsInstance<QOM.IsNotNull>()
        .mapTo(mutableSetOf()) { it.`$field`().name }

/** The MySQL SERIAL columns, which are mandatory and unique. */
internal fun QOM.CreateTable.serialColumns(dialect: SourceDialect): List<TableField<*, *>> =
    columns().filter { dialect == SourceDialect.MYSQL && it.dataType.isMySqlSerial() }

internal fun QOM.CreateTable.columns(): List<TableField<*, *>> = `$tableElements`().filterIsInstance<TableField<*, *>>()

internal fun QOM.CreateTable.columnNames(): Set<String> = columns().mapTo(mutableSetOf()) { it.name }

internal fun Constraint.localColumns(): Set<String> {
    val fields =
        when (this) {
            is QOM.PrimaryKey -> `$fields`()
            is QOM.UniqueKey -> `$fields`()
            is QOM.ForeignKey -> `$fields`()
            else -> emptyList()
        }
    return fields.mapTo(linkedSetOf()) { it.name }
}
