package fr.aphp.sashimi.parser

import org.jooq.Constraint
import org.jooq.Name
import org.jooq.TableField
import org.jooq.impl.QOM
import java.util.IdentityHashMap

/** Resolve additions against preceding declarations, retaining CREATE order. */
internal class TableDefinitions(
    private val warn: (String) -> Unit,
    private val debug: (String) -> Unit,
) {
    private val declarations = mutableListOf<QOM.CreateTable>()
    private val latestIndex = mutableMapOf<Name, Int>()

    // ALTER appends the same CHECK objects. Equal conditions may have different source spellings.
    private val sources = IdentityHashMap<QOM.Check, String>()

    fun sourceOf(check: QOM.Check): String? = sources[check]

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
        if (!statement.addsConstraints) {
            latestIndex[name] = declarations.size
            val columns = definition.columnNames()
            val valid =
                definition.`$tableElements`().filterNot {
                    it is Constraint && rejectsUnknownColumns(target, columns, it)
                }
            declarations.add(definition.`$tableElements`(valid))
        } else {
            val constraints = definition.`$tableElements`().filterIsInstance<Constraint>()
            if (constraints.isNotEmpty()) append(name, target, constraints)
        }
    }

    /** Keep missing names for external references. Only ambiguity has no usable name. */
    fun resolve(name: Name): Name? {
        if (name in latestIndex) return name
        val candidates =
            latestIndex.keys.filter {
                it.last() == name.last() && (it.qualifier() == null || name.qualifier() == null)
            }
        val label = name.unquotedName()
        return when (candidates.size) {
            0 -> name
            1 -> candidates.single().also { debug("Table name $label resolved to ${it.unquotedName()}") }
            else -> {
                warn("Table name $label is ambiguous: ${candidates.joinToString { it.unquotedName().toString() }}")
                null
            }
        }
    }

    private fun append(
        name: Name,
        target: String,
        constraints: List<Constraint>,
    ) {
        val resolved = resolve(name) ?: return
        val index = latestIndex[resolved]
        if (index == null) {
            val labels = constraints.joinToString { it.label() }
            warn("ALTER TABLE '$target' skipped: no preceding CREATE TABLE for $labels")
            return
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
