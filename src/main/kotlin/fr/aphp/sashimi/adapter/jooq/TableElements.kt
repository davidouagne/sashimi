package fr.aphp.sashimi.adapter.jooq

/**
 * Keeps the Data Knowledge of the columns and constraints of [table] (ADR-0008). The rest is blanked in
 * [source], so jOOQ offsets still refer to the original input, and recorded in [ignored] or [losses].
 */
internal class TableElements(
    private val table: String,
    private val isOracle: Boolean,
    private val source: StringBuilder,
    private val ignored: MutableSet<String>,
    private val losses: MutableList<DdlScript.Loss>,
) {
    private class Insertion(
        val offset: Int,
        val text: String,
    )

    // Standard types, and facts that a dropped clause implied. The text they replace always leaves enough room.
    private val insertions = mutableListOf<Insertion>()

    /** Keeps the column list held by [body] and returns its remaining tokens. */
    fun retainColumnList(body: List<MatchResult>): List<MatchResult> =
        retain(body, body.commaSeparated().map { element -> element.retainElement() })

    /** Keeps only [constraints] among the ALTER TABLE actions held by [body] and returns the remaining tokens. */
    fun retainConstraints(
        body: List<MatchResult>,
        constraints: List<List<MatchResult>>,
    ): List<MatchResult> = retain(body, constraints.map { it.retainConstraint() })

    /** Drops what follows the column list. */
    fun dropAttributes(attributes: List<MatchResult>) {
        ignored.addAll(attributes.clauseLabels())
        for (index in attributes.topLevel(0)) {
            val word = attributes.word(index)
            if (word in lostAttributes) lose(attributes[index], "$word of table $table is")
        }
    }

    private fun retain(
        body: List<MatchResult>,
        elements: List<List<MatchResult>>,
    ): List<MatchResult> {
        val commas = body.filter { it.value == "," }.iterator()
        val retained = mutableListOf<MatchResult>()
        for (element in elements.filter { it.isNotEmpty() }) {
            if (retained.isNotEmpty()) {
                // Everything between two elements is blanked, so any comma found there can separate them.
                val end = retained.last().range.last
                retained.add(commas.asSequence().first { it.range.first > end })
            }
            retained.addAll(element)
        }
        if (body.isEmpty()) return body
        source.keepOnly(retained, body)
        for (insertion in insertions) {
            source.replace(insertion.offset, insertion.offset + insertion.text.length, insertion.text)
        }
        return retained
    }

    private fun List<MatchResult>.retainElement(): List<MatchResult> {
        val constraint = constraintElement()
        return when {
            constraint != null -> constraint.retainConstraint()
            word(0) == "CONSTRAINT" || word(0) == "EXCLUDE" && word(1) in setOf("USING", "(") -> dropElement("EXCLUDE")
            word(0) == "LIKE" -> dropElement("LIKE")
            isPhysicalElement() -> emptyList<MatchResult>().also { ignored.add(word(0).orEmpty()) }
            isName(0) -> retainColumn()
            // jOOQ reads some other names, such as [ID], or rejects the statement.
            else -> this
        }
    }

    private fun List<MatchResult>.dropElement(label: String): List<MatchResult> {
        lose(first(), "$label of table $table is")
        return emptyList()
    }

    private fun List<MatchResult>.retainConstraint(): List<MatchResult> {
        val keyword = if (word(0) == "CONSTRAINT") 2 else 0
        var headEnd = keyword + if (word(keyword) in setOf("PRIMARY", "FOREIGN")) 2 else 1
        if (word(keyword) == "UNIQUE" && word(headEnd) in setOf("KEY", "INDEX")) headEnd++
        // MySQL allows an index name here.
        if (isName(headEnd) && word(headEnd + 1) in setOf("(", "USING")) headEnd++
        val opening = (headEnd until size).firstOrNull { word(it) == "(" } ?: return this
        var end = groupEnd(opening)
        ignored.addAll(subList(headEnd, opening).clauseLabels())
        if (word(end) == "REFERENCES") end = clauseEnd(end) ?: end
        ignored.addAll(subList(end, size).clauseLabels())
        val head = subList(0, headEnd)
        return head + subList(opening, end)
    }

    private fun List<MatchResult>.retainColumn(): List<MatchResult> {
        val typeEnd = typeEnd(1)
        val column = "$table.${first().value}"
        for (change in if (isOracle) subList(1, typeEnd).oracleTypeChanges(column) else emptyList()) {
            change.text?.let { insertions.add(Insertion(change.start.range.first, it)) }
            change.lost?.let { lose(change.start, it) }
        }
        val retained = subList(0, typeEnd).toMutableList()
        val dropped = mutableListOf<List<MatchResult>>()
        var index = typeEnd
        while (index < size) {
            val kept = clauseEnd(index)
            val end = kept ?: droppedEnd(index)
            if (kept != null) retained.addAll(subList(index, end)) else dropped.add(subList(index, end))
            // The KEY of UNIQUE KEY is not a primary key.
            index = if (word(end - 1) == "UNIQUE" && word(end) == "KEY") end + 1 else end
        }
        for (clause in dropped) dropColumnClause(clause, column, hasType = typeEnd > 1)
        val implied = dropped.firstOrNull { it.impliesNotNull() }
        val mandatory = retained.topLevel(0).any { retained.word(it) == "NOT" }
        if (implied != null && !mandatory) insertions.add(Insertion(implied.first().range.first, "NOT NULL"))
        return retained
    }

    private fun dropColumnClause(
        clause: List<MatchResult>,
        column: String,
        hasType: Boolean,
    ) {
        val start = clause.first()
        when {
            clause.isIdentity() -> {
                lose(start, "IDENTITY of column $column is")
            }

            clause.isExpression() && hasType -> {
                lose(start, "expression of virtual column $column is")
            }

            clause.isExpression() -> {
                insertions.add(Insertion(start.range.first, "CLOB"))
                lose(start, "expression and type of virtual column $column are")
            }

            clause.isDefaultNull() -> {}

            clause.word(0) in lostClauses -> {
                lose(start, "${clause.word(0)} of column $column is")
            }

            else -> {
                ignored.addAll(clause.clauseLabels())
            }
        }
    }

    private fun lose(
        clause: MatchResult,
        lost: String,
    ) {
        losses.add(DdlScript.Loss(clause.range.first, "$lost not transcribed"))
    }
}

private val constraintStates = setOf("ENABLE", "DISABLE", "VALIDATE", "NOVALIDATE", "RELY", "NORELY")

private val lostClauses = setOf("DEFAULT", "COMMENT", "KEY")

/** MySQL's COMMENT = '…' and the columns that PostgreSQL takes from another table. */
private val lostAttributes = setOf("COMMENT", "INHERITS")

/** Words that need no report: NULL is the default, and the others are already losses. */
private val silentWords = setOf("NULL", "KEY", "INHERITS")

/** Words that name a clause only together with the next one. */
private val labelPrefixes = setOf("NOT", "ON", "USING")
private val constraintStarts = setOf("PRIMARY", "UNIQUE", "FOREIGN", "CHECK")

/** True for an identity and for Oracle's DEFAULT ON NULL, whose columns are never null. */
private fun List<MatchResult>.impliesNotNull() = isIdentity() || word(0) == "DEFAULT" && word(1) == "ON"

/** What may follow DEFAULT NULL: nothing, a redundant NULL or a PostgreSQL cast. */
private val nullEnds = setOf(null, "NULL", ":")

/** True for DEFAULT NULL, which states what happens without any DEFAULT. */
private fun List<MatchResult>.isDefaultNull() = word(0) == "DEFAULT" && word(1) == "NULL" && word(2) in nullEnds

/** The first keyword of a dropped clause and any constraint state in it, but never its values. */
internal fun List<MatchResult>.clauseLabels(): List<String> =
    topLevel(0)
        .filter { word(it) in constraintStates || it == 0 && word(it) !in silentWords }
        .map { if (word(it) in labelPrefixes) "${word(it)} ${word(it + 1).orEmpty()}" else word(it).orEmpty() }
        .map { label -> if (label.split(' ').all(plainWord::matches)) label else "unknown" }
        .toList()

/** True for an index, Oracle's supplemental logging or a validity period, unlike a column with the same name. */
private fun List<MatchResult>.isPhysicalElement(): Boolean =
    when (word(0)) {
        "SUPPLEMENTAL" -> word(1) == "LOG"
        "PERIOD" -> word(1) == "FOR"
        "FULLTEXT", "SPATIAL" -> word(1) in setOf("KEY", "INDEX") || drop(1).declaresIndex()
        "KEY", "INDEX" -> drop(1).declaresIndex()
        else -> false
    }

/** True for `[name] [USING method] (columns)`, but not for a type such as `VARCHAR(10)`. */
private fun List<MatchResult>.declaresIndex(): Boolean {
    val name = if (word(0) != "USING" && isName(0)) 1 else 0
    return word(name) == "USING" || word(name) == "(" && isName(name + 1)
}

/** The constraints that an ALTER TABLE with these actions adds. */
internal fun List<MatchResult>.constraintAdditions(): List<List<MatchResult>> =
    commaSeparated()
        .filter { it.first().value.equals("ADD", ignoreCase = true) }
        .flatMap { action ->
            val body = action.drop(1)
            if (body.firstOrNull()?.value == "(" && body.last().value == ")") {
                body.subList(1, body.lastIndex).commaSeparated()
            } else {
                listOf(body)
            }
        }.mapNotNull { it.constraintElement() }

private fun List<MatchResult>.constraintElement(): List<MatchResult>? =
    when {
        word(0) in constraintStarts -> this
        word(0) != "CONSTRAINT" -> null
        // A name may itself be a constraint keyword (CONSTRAINT primary PRIMARY KEY), so check the named form first.
        word(2) in constraintStarts -> this
        // MySQL permits CONSTRAINT without a symbol. Pass the unnamed form to jOOQ.
        word(1) in constraintStarts -> drop(1)
        else -> null
    }

// Quoted values are already single tokens. Commas in keys and CHECK expressions stay inside parentheses.
internal fun List<MatchResult>.commaSeparated(): List<List<MatchResult>> {
    val parts = mutableListOf<List<MatchResult>>()
    var depth = 0
    var start = 0
    for ((index, token) in withIndex()) {
        when {
            token.value == "(" -> depth++
            token.value == ")" -> depth--
            token.value == "," && depth == 0 -> {
                parts.add(subList(start, index).toList())
                start = index + 1
            }
        }
    }
    if (start < size) parts.add(drop(start))
    return parts.filter { it.isNotEmpty() }
}

/** Blanks everything in [body] except the [kept] tokens. */
internal fun StringBuilder.keepOnly(
    kept: List<MatchResult>,
    body: List<MatchResult>,
) {
    if (body.isEmpty()) return
    var next = body.first().range.first
    for (token in kept) {
        blankRange(next until token.range.first)
        next = token.range.last + 1
    }
    blankRange(next..body.last().range.last)
}

internal fun StringBuilder.blankRange(range: IntRange) {
    for (offset in range) {
        if (this[offset] != '\n' && this[offset] != '\r') this[offset] = ' '
    }
}
