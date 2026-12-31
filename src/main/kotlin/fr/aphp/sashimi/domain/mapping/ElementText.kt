package fr.aphp.sashimi.domain.mapping

import fr.aphp.sashimi.domain.sql.SqlForeignKey
import org.hl7.fhir.r4.model.ElementDefinition

internal data class ElementText(
    val short: String,
    val definition: String = "$short.",
) {
    /** Adds the [comment] of the constraint that this element comes from. */
    fun withComment(comment: String?) = if (comment.isNullOrBlank()) this else copy(definition = "$definition $comment")

    fun applyTo(element: ElementDefinition) {
        element.short = short
        element.definition = definition
    }
}

internal class ColumnTexts(
    private val name: String,
) {
    fun column(
        table: String,
        comment: String? = null,
    ): ElementText =
        if (comment.isNullOrBlank()) {
            ElementText("Column $name of table $table")
        } else {
            ElementText(comment.lines().joinToString(" "), comment)
        }

    val value get() = ElementText("Value of column $name")
    val primaryKey get() = ElementText("Primary key member", "True: column $name is a member of the primary key.")
    val uniqueKey get() = ElementText("Unique key name", "Name of the unique key constraint column $name belongs to.")
    val precision get() = ElementText("Numeric precision", "Numeric precision of column $name.")
    val scale get() = ElementText("Numeric scale", "Numeric scale of column $name.")
}

internal class ForeignKeyTexts(
    fk: SqlForeignKey,
    targetSdName: String,
) {
    private val columns = fk.localColumns.joinToString(", ")
    private val target = fk.targetTable
    val foreignKey =
        ElementText("Foreign key to $targetSdName", "Foreign key from column $columns to table $target.")
            .withComment(fk.comment)
    val reference = ElementText("Referenced row of $target", "Row of the referenced table $target.")
    val targetColumn =
        ElementText(
            "Target column in $target",
            "Column of the referenced table $target that column $columns references.",
        )
}
