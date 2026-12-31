package fr.aphp.sashimi.adapter.jooq

import org.jooq.Name
import org.jooq.impl.QOM

internal class SqlComments {
    /** The SQL keyword after COMMENT ON. */
    private enum class CommentKind { TABLE, COLUMN, CONSTRAINT }

    private data class Target(
        val name: Name,
        val kind: CommentKind,
    ) {
        val table: Name? get() = if (kind == CommentKind.TABLE) name else name.qualifier()
    }

    private data class Entry(
        val target: Target,
        val spelling: String,
        val offset: Int,
        val text: String?,
    )

    private val entries = mutableListOf<Entry>()
    private val attached = mutableMapOf<Target, Entry>()
    private val tables = mutableSetOf<Name>()

    /**
     * Records [query]; [spelling] is the target as written and [offset] its statement's, both used only in warnings.
     * When [isConstraint], the column that [query] names is a constraint.
     */
    fun add(
        query: QOM.CommentOn,
        spelling: String?,
        offset: Int,
        isConstraint: Boolean = false,
    ) {
        val columnKind = if (isConstraint) CommentKind.CONSTRAINT else CommentKind.COLUMN
        // Views, functions and other objects never carry a table or column comment.
        val target =
            when (query.`$objectType`()) {
                QOM.CommentObjectType.TABLE -> query.`$table`()?.let { Target(it.qualifiedName, CommentKind.TABLE) }
                QOM.CommentObjectType.COLUMN -> query.`$field`()?.let { Target(it.qualifiedName, columnKind) }
                else -> null
            } ?: return
        entries.add(Entry(target, spelling ?: target.name.toString(), offset, query.`$comment`().comment))
    }

    /** Points each comment at the declared table its name resolves to, and drops comments on ambiguous names. */
    fun resolveTables(definitions: TableDefinitions) {
        val iterator = entries.listIterator()
        while (iterator.hasNext()) {
            val resolved = iterator.next().resolvedBy(definitions)
            if (resolved == null) iterator.remove() else iterator.set(resolved)
        }
    }

    /** Null when the table name is ambiguous: that was already reported, so no orphan comment is reported too. */
    private fun Entry.resolvedBy(definitions: TableDefinitions): Entry? {
        val table = target.table ?: return this
        return when (val resolution = definitions.resolve(table, offset.takeUnless { text.isNullOrBlank() })) {
            is TableResolution.Ambiguous -> {
                null
            }

            is TableResolution.Missing -> {
                this
            }

            is TableResolution.Declared -> {
                val declared = resolution.name
                val name =
                    if (target.kind == CommentKind.TABLE) declared else declared.append(target.name.unqualifiedName())
                copy(target = Target(name, target.kind))
            }
        }
    }

    /** Marks the first comment on table [name] as used and returns its text, unless blank. */
    fun attachToTable(name: Name): String? {
        tables.add(name)
        return attach(Target(name, CommentKind.TABLE))
    }

    /** Marks the first comment on column [name] as used and returns its text, unless blank. */
    fun attachToColumn(name: Name): String? = attach(Target(name, CommentKind.COLUMN))

    /** Marks the first comment on constraint [name] of [table] as used and returns its text, unless blank. */
    fun attachToConstraint(
        table: Name,
        name: Name,
    ): String? = attach(Target(table.append(name.unqualifiedName()), CommentKind.CONSTRAINT))

    private fun attach(target: Target): String? {
        val entry = entries.firstOrNull { it.target == target } ?: return null
        attached[target] = entry
        return entry.text?.takeIf { it.isNotBlank() }
    }

    fun warnUnused(
        skippedTables: Set<Name>,
        lose: (offset: Int, message: String) -> Unit,
    ) {
        for (entry in entries) {
            val target = entry.target
            val first = attached[target]
            if (first === entry || entry.text.isNullOrBlank() || target.table in skippedTables) continue
            val label = "COMMENT ON ${target.kind.name} ${entry.spelling}"
            if (first != null) {
                lose(entry.offset, "duplicate $label: ignored")
            } else {
                val missing = if (target.table in tables) target.kind.name.lowercase() else "table"
                lose(entry.offset, "$label matches no $missing: ignored")
            }
        }
    }
}

// Keep the spelling for diagnostics independently of the identifier forms jOOQ resolves.
internal fun List<MatchResult>.commentTarget(sql: String): String? {
    if (!first().value.equals("COMMENT", ignoreCase = true)) return null
    val kind = getOrNull(2)?.value?.uppercase()
    val start = TARGET_AFTER_THREE_KEYWORDS
    val end = indexOfLast { it.value.equals("IS", ignoreCase = true) }
    return if (kind in setOf("TABLE", "COLUMN", "CONSTRAINT") && end > start) {
        sql.substring(this[start].range.first, this[end - 1].range.last + 1)
    } else {
        null
    }
}
