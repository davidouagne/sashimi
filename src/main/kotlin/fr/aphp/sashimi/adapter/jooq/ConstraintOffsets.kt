package fr.aphp.sashimi.adapter.jooq

import org.jooq.Constraint
import java.util.IdentityHashMap

/** Where the constraints of a kept statement are written, by first keyword: jOOQ keeps no source positions. */
internal fun List<MatchResult>.constraintOffsets(): Map<String, List<Int>> =
    commaSeparated()
        .flatMap { element ->
            val constraint = element.constraintElement()
            if (constraint != null) {
                val keyword = constraint.word(if (constraint.word(0) == "CONSTRAINT") 2 else 0).orEmpty()
                listOf(keyword to element.first().range.first)
            } else {
                element
                    .topLevel(1)
                    .mapNotNull { index ->
                        inlineConstraints[element.word(index)]?.let { it to element[index].range.first }
                    }.toList()
            }
        }.groupBy({ it.first }, { it.second })

private val inlineConstraints = listOf("PRIMARY", "UNIQUE", "CHECK").associateWith { it } + ("REFERENCES" to "FOREIGN")

/** The source offset of each constraint, or of its statement when the constraint cannot be located. */
internal class ConstraintOffsets {
    private val offsets = IdentityHashMap<Constraint, Int>()

    operator fun get(constraint: Constraint): Int = offsets.getValue(constraint)

    fun locate(
        constraints: List<Constraint>,
        statement: DdlScript.Statement,
    ) {
        for ((keyword, group) in constraints.groupBy { it.kind().substringBefore(' ') }) {
            // A count mismatch makes positional matching unsafe.
            val located = statement.constraintOffsets[keyword]?.takeIf { it.size == group.size }
            group.forEachIndexed { index, constraint -> offsets[constraint] = located?.get(index) ?: statement.offset }
        }
    }
}
