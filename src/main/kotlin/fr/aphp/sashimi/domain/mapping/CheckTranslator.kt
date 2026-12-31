package fr.aphp.sashimi.domain.mapping

import fr.aphp.sashimi.domain.mapping.StructureDefinitionMapper.ColumnContext
import fr.aphp.sashimi.domain.sql.CheckCondition
import fr.aphp.sashimi.domain.sql.CheckOperand
import fr.aphp.sashimi.domain.sql.ComparisonOperator
import fr.aphp.sashimi.domain.sql.SourceDialect

internal class CheckTranslator(
    private val columns: Map<String, ColumnContext>,
    private val dialect: SourceDialect,
) {
    private class Unsupported(
        reason: String,
    ) : RuntimeException(reason)

    private fun unsupported(reason: String): Nothing = throw Unsupported(reason)

    fun translate(
        condition: CheckCondition,
        onUnsupported: (String) -> Unit,
    ): String? =
        try {
            val body = render(condition)
            if (condition is CheckCondition.NullTest && condition.negated) body else "($body).empty() or ($body)"
        } catch (e: Unsupported) {
            onUnsupported(e.message.orEmpty())
            null
        }

    private fun render(condition: CheckCondition): String =
        when (condition) {
            is CheckCondition.Unsupported -> unsupported(condition.reason)
            is CheckCondition.NullTest -> {
                val path = column(condition.operand).valuePath
                if (condition.negated) "$path.exists()" else "$path.empty()"
            }
            is CheckCondition.Comparison -> comparison(condition)
            is CheckCondition.Membership -> membership(condition)
            is CheckCondition.Between -> {
                val column = column(condition.operand)
                val lower = renderOperand(column, condition.lower)
                val upper = renderOperand(column, condition.upper)
                "(${column.valuePath} >= $lower and ${column.valuePath} <= $upper)"
            }
            is CheckCondition.Logical ->
                "(${render(condition.left)}) ${condition.operator.name.lowercase()} (${render(condition.right)})"
            is CheckCondition.Not -> {
                val inner = render(condition.condition)
                if (condition.condition is CheckCondition.Between) "$inner.not()" else "($inner).not()"
            }
        }

    private fun comparison(check: CheckCondition.Comparison): String {
        if (check.left is CheckOperand.Unsupported) unsupported(check.left.reason)
        val operator =
            when (check.operator) {
                ComparisonOperator.EQ -> "="
                ComparisonOperator.NE -> "!="
                ComparisonOperator.LT -> "<"
                ComparisonOperator.LE -> "<="
                ComparisonOperator.GT -> ">"
                ComparisonOperator.GE -> ">="
            }
        return if (check.left is CheckOperand.Column) {
            val left = column(check.left)
            "${left.valuePath} $operator ${renderOperand(left, check.right)}"
        } else {
            val right = column(check.right)
            "${renderOperand(right, check.left)} $operator ${right.valuePath}"
        }
    }

    private fun membership(check: CheckCondition.Membership): String {
        val column = column(check.operand)
        if (check.values.isEmpty()) unsupported("empty IN list")
        val values =
            check.values.joinToString(" | ") {
                if (it is CheckOperand.Column) unsupported("non-literal IN list")
                renderOperand(column, it)
            }
        return "${column.valuePath} in ($values)"
    }

    private fun column(operand: CheckOperand): ColumnContext {
        if (operand is CheckOperand.Unsupported) unsupported(operand.reason)
        if (operand !is CheckOperand.Column) unsupported("expected column")
        val column = columns[operand.name] ?: unsupported("unknown column ${operand.name}")
        val qualifier = operand.qualifier
        val table = column.tableName
        if (qualifier != null && qualifier != table && qualifier != table.substringAfterLast('.')) {
            unsupported("unknown column $qualifier.${operand.name}")
        }
        if (column.foreignKeys.isNotEmpty()) unsupported("foreign key column ${operand.name}")
        return column
    }

    private fun renderOperand(
        reference: ColumnContext,
        other: CheckOperand,
    ): String {
        val type = reference.family()
        if (dialect == SourceDialect.MYSQL && type == TypeFamily.STRING) unsupported("MYSQL string comparison")
        return when (other) {
            is CheckOperand.Unsupported -> unsupported(other.reason)
            is CheckOperand.Column -> {
                val target = column(other)
                if (target.family() != type) unsupported("incompatible types $type and ${target.family()}")
                target.valuePath
            }
            is CheckOperand.Numeric -> {
                if (type != TypeFamily.NUMERIC) unsupported("numeric literal against $type")
                other.value
            }
            is CheckOperand.Text -> {
                if (type != TypeFamily.STRING) unsupported("string literal against $type")
                reference.stringLiteral(other.value)
            }
        }
    }

    private fun ColumnContext.family(): TypeFamily =
        when (fhirType) {
            "integer", "integer64", "decimal" -> TypeFamily.NUMERIC
            else -> TypeFamily(fhirType)
        }

    private fun ColumnContext.stringLiteral(value: String): String {
        if (dialect == SourceDialect.ORACLE && value.isEmpty()) unsupported("Oracle NULL literal")
        val size = column.length
        if (column.sqlType in setOf("CHAR", "NCHAR") && size > 1 && value.codePointCount(0, value.length) != size) {
            unsupported("${column.sqlType}($size) literal length")
        }
        val text =
            value
                .replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
        return "'$text'"
    }
}

/** FHIR types that FHIRPath can compare with each other: the numeric types form one family. */
@JvmInline
private value class TypeFamily(
    private val name: String,
) {
    override fun toString() = name

    companion object {
        val NUMERIC = TypeFamily("numeric")
        val STRING = TypeFamily("string")
    }
}

private val reservedWords =
    setOf("true", "false", "and", "or", "xor", "implies", "in", "contains", "as", "is", "div", "mod")

/** FHIRPath to the column's value: reserved names are quoted, wrapped columns go through `.value`. */
private val ColumnContext.valuePath: String
    get() {
        val identifier = if (elementName in reservedWords) "`$elementName`" else elementName
        return if (wrapped) "$identifier.value" else identifier
    }
