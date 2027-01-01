package fr.aphp.sashimi.adapter.jooq

/**
 * One action of an ALTER TABLE: [verb] applied to [body], whose keywords start at [offset].
 * An action that [followsWithoutComma] another one is never read, only reported.
 */
internal class AlterAction(
    private val verb: String,
    private val body: List<MatchResult>,
    val offset: Int,
    followsWithoutComma: Boolean,
) {
    private val isRead = verb == "ADD" && !followsWithoutComma
    private val constraint = if (isRead) body.constraintElement() else null

    /** The column that this action adds, or null for any other action. */
    val column: AddedColumn? = if (isRead && constraint == null && physicalLabel == null) body.addedColumn() else null

    /** The column or constraint that this action adds, or null for any other action. */
    val addition: List<MatchResult>? get() = constraint ?: column?.tokens

    /** The action and what it changes, such as `DROP COLUMN A`, but never its values. */
    val description: String
        get() {
            val keyword = body.word(0)?.takeIf { it in changedParts }
            val start = body.skipTableModifiers(if (keyword == null) 0 else 1, inAlter = false)
            val name = if (body.isName(start)) body.subList(start, body.nameEnd(start)) else emptyList()
            return listOfNotNull(verb, keyword, name.joinToString("") { it.value }.ifEmpty { null }).joinToString(" ")
        }

    /** The label of an action on storage or states only, or null if it changes Data Knowledge. */
    val physicalLabel: String?
        get() {
            val part = body.word(0)
            val isPhysical =
                when (verb) {
                    // A column may have one of these names: ADD PARTITION INT.
                    "ADD" -> part in addedParts && body.word(1) !in readableTypes || body.isPhysicalElement()
                    "DROP", "RENAME" -> part in physicalParts
                    "MODIFY" -> part in physicalParts || part in stateParts
                    "ALTER" -> part in physicalParts || part in stateParts || body.setsColumnStorage()
                    "SET" -> part != "SCHEMA" && part != "UNUSED"
                    "NO" -> part != "INHERIT"
                    // Like any clause that Sashimi does not know, an unknown action is taken as physical.
                    else -> verb !in knowledgeVerbs
                }
            val named = part?.takeIf { it in addedParts || it in physicalParts || it in stateParts }
            return if (isPhysical) discarded("ALTER TABLE", verb, named).label else null
        }
}

/** A column declared by [tokens] in an ALTER TABLE, [isConditional] with `IF NOT EXISTS`. */
internal class AddedColumn(
    val tokens: List<MatchResult>,
    val isConditional: Boolean,
) {
    val range: IntRange get() = tokens.first().range.first..tokens.last().range.last
}

private fun List<MatchResult>.addedColumn(): AddedColumn? {
    val start = if (word(0) == "COLUMN") 1 else 0
    val name = skipTableModifiers(start, inAlter = false)
    val tokens = drop(name)
    val isOther = tokens.isPhysicalElement() || tokens.isUnreadConstraint() || tokens.startsOtherAddition()
    val isColumn = tokens.isName(0) && !isOther
    return if (isColumn) AddedColumn(tokens, isConditional = name > start) else null
}

/** What may follow the first word of an addition that is neither a column nor a constraint. */
private val otherAdditions = mapOf("REF" to "(", "SCOPE" to "FOR", "SYSTEM" to "VERSIONING", "VECTOR" to "INDEX")

/** True for Oracle's constraints on a REF column, MariaDB's versioning and the defaults of SQL Server. */
private fun List<MatchResult>.startsOtherAddition(): Boolean {
    val next = otherAdditions[word(0)]
    return word(0) == "DEFAULT" || next != null && next == word(1)
}

/** Verbs that change Data Knowledge whatever follows them. */
private val knowledgeVerbs = setOf("CHANGE", "COMMENT", "INHERIT")

/** Words between a verb and the name of what it changes. */
private val changedParts =
    setOf("CHECK", "COLUMN", "CONSTRAINT", "FOREIGN", "INHERIT", "PRIMARY", "SCHEMA", "TO", "UNIQUE", "UNUSED")
private val addedParts = setOf("OVERFLOW", "PARTITION", "SUBPARTITION", "VALUES")
private val physicalParts =
    addedParts +
        setOf("FULLTEXT", "INDEX", "KEY", "LOB", "NESTED", "SPATIAL", "SUPPLEMENTAL", "UNUSED", "VARRAY")

/** Parts whose existing definition can only change state: the constraints, and DEFAULT ATTRIBUTES. */
private val stateParts = setOf("CHECK", "CONSTRAINT", "DEFAULT", "PRIMARY", "UNIQUE")
private val columnStorage = setOf("(", "COMPRESSION", "INVISIBLE", "STATISTICS", "STORAGE", "VISIBLE")

/** True for PostgreSQL's `[COLUMN] name SET STATISTICS …` and the like. */
private fun List<MatchResult>.setsColumnStorage(): Boolean {
    val change = if (word(0) == "COLUMN") 2 else 1
    return word(change) == "RESET" || word(change) == "SET" && word(change + 1) in columnStorage
}

/** Oracle needs no comma between these actions, and accepts several elements in parentheses after each. */
private val oracleVerbs = setOf("ADD", "DROP", "MODIFY")

/** The actions of an ALTER TABLE, read from the tokens after the table name. */
internal fun List<MatchResult>.alterActions(): List<AlterAction> =
    commaSeparated().flatMap { part ->
        part.withoutSeparators().flatMapIndexed { index, action -> action.ungrouped(followsWithoutComma = index > 0) }
    }

/** Verbs whose own syntax contains other verbs, such as `ALTER COLUMN A DROP NOT NULL`. */
private val wholeVerbs = setOf("ALTER", "CHANGE", "COMMENT", "INHERIT", "RENAME")

private fun List<MatchResult>.withoutSeparators(): List<List<MatchResult>> {
    if (word(0) in wholeVerbs) return listOf(this)
    // After ADD or MODIFY, a COMMENT belongs to the column.
    val next = if (word(0) in oracleVerbs) oracleVerbs else oracleVerbs + "COMMENT"
    val first = if (word(0) in oracleVerbs) 2 else 1
    val starts = listOf(0) + topLevel(0).filter { it >= first && word(it) in next } + size
    return starts.zipWithNext { start, end -> subList(start, end) }
}

private fun List<MatchResult>.ungrouped(followsWithoutComma: Boolean): List<AlterAction> {
    val verb = word(0).orEmpty()
    val opening = if (word(1) == "COLUMN") 2 else 1
    val closing = if (verb in oracleVerbs && word(opening) == "(") closingParenthesis(opening) else null
    if (closing == null) return listOf(toAction(followsWithoutComma))
    val elements = subList(opening + 1, closing).commaSeparated()
    val options = drop(closing + 1)
    return elements.map { AlterAction(verb, it, it.first().range.first, followsWithoutComma) } +
        if (options.isEmpty()) {
            emptyList()
        } else {
            listOf(options.toAction(followsWithoutComma))
        }
}

private fun List<MatchResult>.toAction(followsWithoutComma: Boolean) =
    AlterAction(word(0).orEmpty(), drop(1), first().range.first, followsWithoutComma)
