package fr.aphp.sashimi.domain.sql

/** Dialect a table was read in: Oracle DATE keeps its time, and CHECK translation follows dialect rules. */
enum class SourceDialect { DEFAULT, ORACLE, MYSQL }

enum class ComparisonOperator { EQ, NE, LT, LE, GT, GE }

enum class LogicalOperator { AND, OR }

sealed interface CheckOperand {
    data class Column(
        val name: String,
        val qualifier: String?,
    ) : CheckOperand

    data class Text(
        val value: String,
    ) : CheckOperand

    data class Numeric(
        val value: String,
    ) : CheckOperand

    data class Unsupported(
        val reason: String,
    ) : CheckOperand
}

sealed interface CheckCondition {
    data class Comparison(
        val left: CheckOperand,
        val operator: ComparisonOperator,
        val right: CheckOperand,
    ) : CheckCondition

    data class NullTest(
        val operand: CheckOperand,
        val negated: Boolean,
    ) : CheckCondition

    data class Membership(
        val operand: CheckOperand,
        val values: List<CheckOperand>,
    ) : CheckCondition

    data class Between(
        val operand: CheckOperand,
        val lower: CheckOperand,
        val upper: CheckOperand,
    ) : CheckCondition

    data class Logical(
        val left: CheckCondition,
        val operator: LogicalOperator,
        val right: CheckCondition,
    ) : CheckCondition

    data class Not(
        val condition: CheckCondition,
    ) : CheckCondition

    data class Unsupported(
        val reason: String,
    ) : CheckCondition
}
