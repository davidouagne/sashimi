package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.sql.CheckCondition
import fr.aphp.sashimi.domain.sql.CheckOperand
import fr.aphp.sashimi.domain.sql.ComparisonOperator
import fr.aphp.sashimi.domain.sql.LogicalOperator
import org.jooq.Condition
import org.jooq.Field
import org.jooq.Param
import org.jooq.TableField
import org.jooq.impl.QOM

internal fun Condition.toCheckCondition(): CheckCondition =
    when (this) {
        is QOM.And ->
            CheckCondition.Logical(`$arg1`().toCheckCondition(), LogicalOperator.AND, `$arg2`().toCheckCondition())
        is QOM.Or ->
            CheckCondition.Logical(`$arg1`().toCheckCondition(), LogicalOperator.OR, `$arg2`().toCheckCondition())
        is QOM.Not -> CheckCondition.Not(`$condition`().toCheckCondition())
        is QOM.IsNull -> CheckCondition.NullTest(`$field`().operand(), false)
        is QOM.IsNotNull -> CheckCondition.NullTest(`$field`().operand(), true)
        is QOM.CompareCondition<*, *> -> comparison()
        is QOM.InList<*> -> membership(`$field`(), `$list`())
        is QOM.NotInList<*> -> CheckCondition.Not(membership(`$field`(), `$list`()))
        is QOM.Between<*> -> rangeCheck()
        is QOM.Like, is QOM.NotLike -> CheckCondition.Unsupported("LIKE")
        is QOM.In<*>, is QOM.NotIn<*> -> CheckCondition.Unsupported("subquery")
        else -> CheckCondition.Unsupported("unsupported condition")
    }

private fun QOM.CompareCondition<*, *>.comparison(): CheckCondition {
    val operator =
        when (this) {
            is QOM.Eq<*> -> ComparisonOperator.EQ
            is QOM.Ne<*> -> ComparisonOperator.NE
            is QOM.Lt<*> -> ComparisonOperator.LT
            is QOM.Le<*> -> ComparisonOperator.LE
            is QOM.Gt<*> -> ComparisonOperator.GT
            is QOM.Ge<*> -> ComparisonOperator.GE
            else -> return CheckCondition.Unsupported("unsupported comparison")
        }
    return CheckCondition.Comparison(`$arg1`().operand(), operator, `$arg2`().operand())
}

private fun membership(
    field: Field<*>,
    values: List<Field<*>>,
) = CheckCondition.Membership(field.operand(), values.map { it.operand() })

private fun <T> QOM.Between<T>.rangeCheck(): CheckCondition {
    if (`$symmetric`()) return CheckCondition.Unsupported("BETWEEN SYMMETRIC")
    val field = `$arg1`()
    val lower = `$arg2`()
    val upper = `$arg3`()
    val range = CheckCondition.Between(field.operand(), lower.operand(), upper.operand())
    // jOOQ 3.21 exposes symmetry but not negation. Compare complete renderings so a literal
    // containing "not between" cannot change the operator.
    return when (toString()) {
        field.between(lower, upper).toString() -> range
        field.notBetween(lower, upper).toString() -> CheckCondition.Not(range)
        else -> CheckCondition.Unsupported("unsupported BETWEEN")
    }
}

private fun Field<*>.operand(): CheckOperand =
    when (this) {
        is TableField<*, *> -> CheckOperand.Column(name, qualifiedName.qualifier()?.unquotedName()?.toString())
        is Param<*> ->
            when (val literal = value) {
                is String -> CheckOperand.Text(literal)
                is Number -> CheckOperand.Numeric(literal.toString().toBigDecimal().toPlainString())
                null -> CheckOperand.Unsupported("NULL literal")
                else -> CheckOperand.Unsupported("unsupported literal")
            }
        is QOM.Add<*>, is QOM.Sub<*>, is QOM.Mul<*>, is QOM.Div<*> -> CheckOperand.Unsupported("arithmetic")
        else -> CheckOperand.Unsupported("function ${name.uppercase()}")
    }
