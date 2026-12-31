package fr.aphp.sashimi.adapter.jooq

import org.jooq.Constraint
import org.jooq.Name
import org.jooq.TableField
import org.jooq.impl.QOM
import java.util.IdentityHashMap

/** What a table name refers to among the `CREATE TABLE` declarations of the file. */
internal sealed interface TableResolution {
    /** The name as written, or as declared when the resolution succeeded. */
    val name: Name

    /** A declared table: see [TableDefinitions.resolve] for the order of the rules. */
    data class Declared(
        override val name: Name,
    ) : TableResolution

    /** No declared table matches: the name stays as written, e.g. a table outside the file. */
    data class Missing(
        override val name: Name,
    ) : TableResolution

    /** Several declared tables match: the name stays as written and must not be guessed. */
    data class Ambiguous(
        override val name: Name,
    ) : TableResolution
}

/**
 * Collects the `CREATE TABLE` declarations, folds `ALTER TABLE … ADD` constraints into the
 * preceding one, retaining CREATE order, and resolves table names against the declarations
 * known so far. Unique indexes are placed last, once the whole file is read. [skipped] grows as the
 * file is read: it names the tables that the file creates but that cannot be transcribed.
 */
internal class TableDefinitions(
    private val skipped: Set<Name>,
    private val warn: (String) -> Unit,
    private val debug: (String) -> Unit,
) {
    private val declarations = mutableListOf<QOM.CreateTable>()
    private val latestIndex = mutableMapOf<Name, Int>()

    // ALTER appends the same CHECK objects. Equal conditions may have different source spellings.
    private val sources = IdentityHashMap<QOM.Check, CheckSource>()

    // The constraints that unique indexes amount to, with the name of their table.
    private val indexes = mutableListOf<Pair<Name, List<Constraint>>>()

    // One name may be resolved from several statements: report each outcome once.
    private val reported = mutableSetOf<String>()

    fun sourceOf(check: QOM.Check): CheckSource? = sources[check]

    val tables: List<QOM.CreateTable> get() = declarations

    fun accept(
        definition: QOM.CreateTable,
        statement: DdlScript.Statement,
    ) {
        val checks = definition.`$tableElements`().filterIsInstance<QOM.Check>()
        // A count mismatch makes positional matching unsafe. Leave the rendering as fallback.
        if (checks.size == statement.checkSources.size) {
            checks.forEachIndexed { index, check -> sources[check] = statement.checkSources[index] }
        }
        val name = definition.`$table`().qualifiedName
        val target = name.unquotedName().toString()
        if (statement.role == DdlScript.Role.TABLE) {
            latestIndex[name] = declarations.size
            val columns = definition.columnNames()
            val valid =
                definition.`$tableElements`().filterNot {
                    it is Constraint && rejectsUnknownColumns(target, columns, it)
                }
            declarations.add(definition.`$tableElements`(valid))
        } else {
            val constraints = definition.`$tableElements`().filterIsInstance<Constraint>()
            when {
                statement.role == DdlScript.Role.UNIQUE_INDEX -> indexes.add(name to constraints)
                constraints.isNotEmpty() -> append(name, target, constraints)
            }
        }
    }

    /**
     * Adds the unique indexes, once every table and key is known: exports often create the index that backs
     * a key before the key itself, and such an index adds nothing. Skipped tables are already reported.
     */
    fun placeIndexes() {
        for ((name, constraints) in indexes) {
            val resolution = resolve(name)
            val target = name.unquotedName().toString()
            val label = constraints.joinToString { it.declaredName() }.ifEmpty { "without a name" }
            if (resolution is TableResolution.Declared) {
                val table = declarations[latestIndex.getValue(resolution.name)]
                when {
                    constraints.any { table.hasKeyOn(it.localColumns()) } ->
                        debug("CREATE UNIQUE INDEX $label only backs a key of '$target'")
                    constraints.any { table.hasUniqueNamed(it) } ->
                        warn("CREATE UNIQUE INDEX $label skipped: '$target' has another UNIQUE of that name")
                    else -> append(name, target, constraints)
                }
            } else if (resolution is TableResolution.Missing && name !in skipped) {
                warn("CREATE UNIQUE INDEX $label skipped: no CREATE TABLE for '$target'")
            }
        }
    }

    /**
     * Resolves [name] against the tables declared so far: an unqualified name first in the schema of the
     * [referencing] table, then an exact match, then a unique match on the last part when one side has no schema.
     * A skipped table of the [referencing] schema is missing under its full name, never replaced by another one.
     */
    fun resolve(
        name: Name,
        referencing: Name? = null,
    ): TableResolution {
        val sibling = if (name.qualifier() == null) referencing?.qualifier()?.append(name) else null
        return when {
            sibling != null && sibling in latestIndex -> declaredAs(sibling, name)
            sibling != null && sibling in skipped -> TableResolution.Missing(sibling)
            name in latestIndex -> TableResolution.Declared(name)
            else -> matchLastPart(name)
        }
    }

    private fun declaredAs(
        declared: Name,
        written: Name,
    ): TableResolution {
        reportOnce(debug, "Table name '${written.unquotedName()}' resolved to ${declared.unquotedName()}")
        return TableResolution.Declared(declared)
    }

    private fun matchLastPart(name: Name): TableResolution {
        val candidates =
            latestIndex.keys.filter {
                it.last() == name.last() && (it.qualifier() == null || name.qualifier() == null)
            }
        return when (candidates.size) {
            0 -> {
                TableResolution.Missing(name)
            }

            1 -> {
                declaredAs(candidates.single(), name)
            }

            else -> {
                val names = candidates.joinToString { it.unquotedName().toString() }
                reportOnce(warn, "Knowledge Loss: table name '${name.unquotedName()}' is ambiguous: $names")
                TableResolution.Ambiguous(name)
            }
        }
    }

    private fun reportOnce(
        log: (String) -> Unit,
        message: String,
    ) {
        if (reported.add(message)) log(message)
    }

    private fun append(
        name: Name,
        target: String,
        constraints: List<Constraint>,
    ) {
        val index =
            when (val resolution = resolve(name)) {
                is TableResolution.Declared -> latestIndex.getValue(resolution.name)
                is TableResolution.Ambiguous -> return
                is TableResolution.Missing -> {
                    val labels = constraints.joinToString { it.label() }
                    warn("ALTER TABLE '$target' skipped: no preceding CREATE TABLE for $labels")
                    return
                }
            }
        val table = declarations[index]
        val elements = table.`$tableElements`().toMutableList()
        val columns = table.columnNames()
        for (constraint in constraints) {
            if (rejectsUnknownColumns(target, columns, constraint)) continue
            if (constraint is QOM.PrimaryKey && elements.any { it is QOM.PrimaryKey }) {
                warn("Table '$target' already has a primary key, skipping ${constraint.label()}")
            } else {
                elements.add(constraint)
            }
        }
        declarations[index] = table.`$tableElements`(elements)
    }

    private fun QOM.CreateTable.columnNames(): Set<String> =
        `$tableElements`().filterIsInstance<TableField<*, *>>().mapTo(mutableSetOf()) { it.name }

    /** Warns and returns true when [constraint] names a local column that [columns] does not declare. */
    private fun rejectsUnknownColumns(
        table: String,
        columns: Set<String>,
        constraint: Constraint,
    ): Boolean {
        val unknown = constraint.localColumns() - columns
        if (unknown.isEmpty()) return false
        val noun = if (unknown.size == 1) "column" else "columns"
        warn("Table '$table': ${constraint.description()} skipped: unknown $noun ${unknown.joinToString()}")
        return true
    }
}

private fun QOM.CreateTable.hasUniqueNamed(index: Constraint): Boolean {
    val names = `$tableElements`().filterIsInstance<QOM.UniqueKey>().map { it.declaredName() }
    return index is QOM.UniqueKey && index.declaredName().isNotBlank() && index.declaredName() in names
}

private fun QOM.CreateTable.hasKeyOn(columns: Set<String>): Boolean {
    val constraints = `$tableElements`().filterIsInstance<Constraint>()
    val keys = constraints.filter { it is QOM.PrimaryKey || it is QOM.UniqueKey }
    return keys.any { it.localColumns() == columns }
}

private fun Constraint.localColumns(): Set<String> {
    val fields =
        when (this) {
            is QOM.PrimaryKey -> `$fields`()
            is QOM.UniqueKey -> `$fields`()
            is QOM.ForeignKey -> `$fields`()
            else -> emptyList()
        }
    return fields.mapTo(linkedSetOf()) { it.name }
}

private fun Constraint.kind(): String =
    when (this) {
        is QOM.PrimaryKey -> "PRIMARY KEY"
        is QOM.ForeignKey -> "FOREIGN KEY"
        is QOM.UniqueKey -> "UNIQUE"
        is QOM.Check -> "CHECK"
        else -> "constraint"
    }

private fun Constraint.declaredName(): String = `$name`().last().orEmpty()

/** The constraint's name, or its kind when it is anonymous. */
private fun Constraint.label(): String = declaredName().ifBlank { kind() }

/** The constraint's kind, followed by its name when it has one. */
private fun Constraint.description(): String = declaredName().let { if (it.isBlank()) kind() else "${kind()} $it" }
