package fr.aphp.sashimi.parser

import org.jooq.Constraint
import org.jooq.Name
import org.jooq.impl.QOM
import java.util.IdentityHashMap

/** Resolve additions against preceding declarations, retaining CREATE order. */
internal class TableDefinitions(
    private val warn: (String) -> Unit,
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
        if (!statement.addsConstraints) {
            latestIndex[name] = declarations.size
            declarations.add(definition)
        } else {
            append(name, definition.`$tableElements`().filterIsInstance<Constraint>())
        }
    }

    private fun append(
        name: Name,
        constraints: List<Constraint>,
    ) {
        if (constraints.isEmpty()) return
        val index = latestIndex[name]
        val target = name.unquotedName().toString()
        if (index == null) {
            val labels = constraints.joinToString { it.label() }
            warn("ALTER TABLE '$target' skipped: no preceding CREATE TABLE for $labels")
            return
        }
        val table = declarations[index]
        val elements = table.`$tableElements`().toMutableList()
        for (constraint in constraints) {
            if (constraint is QOM.PrimaryKey && elements.any { it is QOM.PrimaryKey }) {
                warn("Table '$target' already has a primary key, skipping ${constraint.label()}")
            } else {
                elements.add(constraint)
            }
        }
        declarations[index] = table.`$tableElements`(elements)
    }

    private fun Name.label(fallback: String): String = last().orEmpty().ifBlank { fallback }

    private fun Constraint.label(): String =
        when (this) {
            is QOM.PrimaryKey -> `$name`().label("PRIMARY KEY")
            is QOM.ForeignKey -> `$name`().label("FOREIGN KEY")
            is QOM.UniqueKey -> `$name`().label("UNIQUE")
            is QOM.Check -> `$name`().label("CHECK")
            else -> "constraint"
        }
}
