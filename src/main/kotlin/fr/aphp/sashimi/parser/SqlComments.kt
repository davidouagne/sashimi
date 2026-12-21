package fr.aphp.sashimi.parser

import org.jooq.Name
import org.jooq.impl.QOM

internal class SqlComments {
    /** The SQL keyword after COMMENT ON. */
    private enum class CommentKind { TABLE, COLUMN }

    private data class Target(
        val name: Name,
        val kind: CommentKind,
    ) {
        val table: Name? get() = if (kind == CommentKind.COLUMN) name.qualifier() else name
    }

    private data class Entry(
        val target: Target,
        val spelling: String,
        val text: String?,
    )

    private val entries = mutableListOf<Entry>()
    private val attached = mutableMapOf<Target, Entry>()
    private val tables = mutableSetOf<Name>()

    /** Records [query]; [spelling] is the target as written, used only in warnings. */
    fun add(
        query: QOM.CommentOn,
        spelling: String?,
    ) {
        // Views, functions and other objects never carry a table or column comment.
        val target =
            when (query.`$objectType`()) {
                QOM.CommentObjectType.TABLE -> query.`$table`()?.let { Target(it.qualifiedName, CommentKind.TABLE) }
                QOM.CommentObjectType.COLUMN -> query.`$field`()?.let { Target(it.qualifiedName, CommentKind.COLUMN) }
                else -> null
            } ?: return
        entries.add(Entry(target, spelling ?: target.name.toString(), query.`$comment`().comment))
    }

    fun resolveTables(definitions: TableDefinitions) {
        val iterator = entries.listIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val target = entry.target
            val table = target.table ?: continue
            val resolved = definitions.resolve(table)
            if (resolved == null) {
                // Ambiguity was already reported. Do not also report an orphan comment.
                iterator.remove()
            } else if (resolved != table) {
                val name =
                    if (target.kind == CommentKind.TABLE) resolved else resolved.append(target.name.unqualifiedName())
                iterator.set(entry.copy(target = Target(name, target.kind)))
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

    private fun attach(target: Target): String? {
        val entry = entries.firstOrNull { it.target == target } ?: return null
        attached[target] = entry
        return entry.text?.takeIf { it.isNotBlank() }
    }

    fun warnUnused(
        skippedTables: Set<Name>,
        warn: (String) -> Unit,
    ) {
        for (entry in entries) {
            val target = entry.target
            val first = attached[target]
            if (first === entry || entry.text.isNullOrBlank() || target.table in skippedTables) continue
            val label = "COMMENT ON ${target.kind.name} ${entry.spelling}"
            if (first != null) {
                warn("duplicate $label: ignored")
            } else {
                val missing = if (target.kind == CommentKind.COLUMN && target.table in tables) "column" else "table"
                warn("$label matches no $missing: ignored")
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
    return if ((kind == "TABLE" || kind == "COLUMN") && end > start) {
        sql.substring(this[start].range.first, this[end - 1].range.last + 1)
    } else {
        null
    }
}
