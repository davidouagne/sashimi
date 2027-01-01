package fr.aphp.sashimi.domain.mapping

import ca.uhn.fhir.context.FhirContext
import fr.aphp.sashimi.adapter.jooq.SqlTableParser
import org.hl7.fhir.r4.model.Base
import org.hl7.fhir.r4.model.BooleanType
import org.hl7.fhir.r4.model.DateTimeType
import org.hl7.fhir.r4.model.DecimalType
import org.hl7.fhir.r4.model.ElementDefinition
import org.hl7.fhir.r4.model.IntegerType
import org.hl7.fhir.r4.model.Property
import org.hl7.fhir.r4.model.StringType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class CheckTranslationTest {
    private val engine = FhirContext.forR4().newFhirPath()

    private class Row(
        vararg fields: Pair<String, Base>,
    ) : Base() {
        private val values = fields.toMap()

        override fun fhirType() = "Row"

        override fun listChildren(children: MutableList<Property>) = Unit

        override fun getProperty(
            hash: Int,
            name: String,
            checkValid: Boolean,
        ): Array<Base> = listOfNotNull(values[name]).toTypedArray()

        override fun getIdBase(): String? = null

        override fun setIdBase(value: String?) = Unit

        override fun copy() = Row(*values.toList().toTypedArray())
    }

    private fun constraint(
        ddl: String,
        dialect: String = "DEFAULT",
    ): ElementDefinition.ElementDefinitionConstraintComponent {
        val tables = SqlTableParser().parse("CREATE TABLE T ($ddl);", dialect)
        val sd = StructureDefinitionMapper().map(tables).successes.single()
        return sd.differential.elementFirstRep.constraintFirstRep
    }

    private fun evaluate(
        expression: String,
        row: Row,
    ) = engine.evaluate(row, expression, BooleanType::class.java).single().booleanValue()

    private fun example(
        condition: String,
        body: String,
        valid: Row,
        invalid: Row,
        dialect: String = "DEFAULT",
    ) = dynamicTest("$dialect $condition") {
        val columns =
            "BEGINN TIMESTAMP, ENDE TIMESTAMP, FLAG CHAR(1), FALL_ID DECIMAL(9,2), CODE CHAR(3), NOTE VARCHAR(50)"
        val check = constraint("$columns, CHECK ($condition)", dialect)
        val expected = if (body == "flag.exists()") body else "($body).empty() or ($body)"
        assertEquals(expected, check.expression)
        assertEquals(ElementDefinition.ConstraintSeverity.ERROR, check.severity)
        engine.parse(check.expression)
        assertEquals(true, evaluate(check.expression, valid), "valid")
        assertEquals(false, evaluate(check.expression, invalid), "invalid")
        assertEquals(condition != "FLAG IS NOT NULL", evaluate(check.expression, Row()), "absent")
    }

    private fun flag(value: String) = Row("flag" to StringType(value))

    private fun number(value: String) = Row("fallId" to Row("value" to DecimalType(value)))

    @Test
    fun `a column called TRUE is a path even when missing`() {
        val check = constraint(""""TRUE" VARCHAR(10), CHECK ("TRUE" IS NOT NULL)""")
        assertEquals("`true`.exists()", check.expression)
        engine.parse(check.expression)
        assertEquals(true, evaluate(check.expression, Row("true" to StringType("yes"))))
        assertEquals(false, evaluate(check.expression, Row()))
    }

    @Test
    fun `a comparison passes when only one of its columns is absent`() {
        val check = constraint("BEGINN TIMESTAMP, ENDE TIMESTAMP, CHECK (BEGINN <= ENDE)")
        assertEquals(true, evaluate(check.expression, Row("beginn" to DateTimeType("2020-01-02"))))
        assertEquals(true, evaluate(check.expression, Row("ende" to DateTimeType("2020-01-01"))))
    }

    @Test
    fun `an integer column compares with a decimal literal`() {
        val check = constraint("N INTEGER, CHECK (N >= 1.5)")
        assertEquals("(n.value >= 1.5).empty() or (n.value >= 1.5)", check.expression)
        assertEquals(true, evaluate(check.expression, Row("n" to Row("value" to IntegerType(2)))))
        assertEquals(false, evaluate(check.expression, Row("n" to Row("value" to IntegerType(1)))))
    }

    @Test
    fun `a BIGINT column compares with literals and other numeric columns`() {
        val check = constraint("N BIGINT, M INTEGER, CHECK (N > 0 AND N >= M)")
        assertEquals(ElementDefinition.ConstraintSeverity.ERROR, check.severity)
        val maxBigint = Row("value" to DecimalType("9223372036854775807"))
        val valid = Row("n" to maxBigint, "m" to Row("value" to IntegerType(1)))
        assertEquals(true, evaluate(check.expression, valid))
        assertEquals(false, evaluate(check.expression, Row("n" to Row("value" to DecimalType("-1")))))
    }

    @Test
    fun `a TIMESTAMP WITH TIME ZONE column compares with other dateTime columns`() {
        val check = constraint("SENT TIMESTAMP WITH TIME ZONE, CREATED TIMESTAMP, CHECK (SENT >= CREATED)")
        assertEquals("(sent >= created).empty() or (sent >= created)", check.expression)
        assertEquals(ElementDefinition.ConstraintSeverity.ERROR, check.severity)
        val created = "created" to DateTimeType("2020-01-01T10:00:00Z")

        fun sent(time: String) = Row("sent" to DateTimeType("2020-01-01T$time:00+01:00"), created)

        // 11:30+01:00 is 10:30Z, and 10:30+01:00 is 09:30Z.
        assertEquals(true, evaluate(check.expression, sent("11:30")))
        assertEquals(false, evaluate(check.expression, sent("10:30")))
    }

    @TestFactory
    fun comparisons() =
        listOf(
            example("FLAG IS NULL", "flag.empty()", Row(), flag("J")),
            example("FLAG IS NOT NULL", "flag.exists()", flag("J"), Row()),
            example("T.FLAG = 'J'", "flag = 'J'", flag("J"), flag("N")),
            example("FLAG = 'J'", "flag = 'J'", flag("J"), flag("N")),
            example("FLAG <> 'N'", "flag != 'N'", flag("J"), flag("N")),
            example("FLAG != 'N'", "flag != 'N'", flag("J"), flag("N")),
            example("FALL_ID >= -1.5", "fallId.value >= -1.5", number("-1.5"), number("-2")),
            example("0 > FALL_ID", "0 > fallId.value", number("-1"), number("0")),
            example("FALL_ID IN (0,1)", "fallId.value in (0 | 1)", number("1"), number("2")),
            example("FALL_ID < 0", "fallId.value < 0", number("-1"), number("0")),
            example("FALL_ID > 0", "fallId.value > 0", number("1"), number("0"), dialect = "MYSQL"),
            example("FLAG IS NULL", "flag.empty()", Row(), flag("J"), dialect = "MYSQL"),
            example("CODE = 'ABC'", "code = 'ABC'", Row("code" to StringType("ABC")), Row("code" to StringType("XYZ"))),
        )

    @TestFactory
    fun compoundChecks() =
        listOf(
            example(
                "FLAG = 'J' AND NOTE = 'ok'",
                "(flag = 'J') and (note = 'ok')",
                flag("J"),
                flag("N"),
            ),
            example(
                "FLAG = 'J' OR NOTE = 'ok'",
                "(flag = 'J') or (note = 'ok')",
                Row("flag" to StringType("N"), "note" to StringType("ok")),
                Row("flag" to StringType("N"), "note" to StringType("no")),
            ),
            example("FLAG IN ('J','N')", "flag in ('J' | 'N')", flag("N"), flag("X")),
            example("FLAG NOT IN ('J','N')", "(flag in ('J' | 'N')).not()", flag("X"), flag("J")),
            example("FALL_ID BETWEEN 1 AND 2", "(fallId.value >= 1 and fallId.value <= 2)", number("1"), number("3")),
            example(
                "FALL_ID NOT BETWEEN 1 AND 2",
                "(fallId.value >= 1 and fallId.value <= 2).not()",
                number("3"),
                number("1"),
            ),
            example(
                "NOT (FLAG = 'N' OR (FLAG = 'X' AND FLAG <> 'J'))",
                "((flag = 'N') or ((flag = 'X') and (flag != 'J'))).not()",
                flag("J"),
                flag("X"),
            ),
            example(
                "BEGINN <= ENDE",
                "beginn <= ende",
                Row("beginn" to DateTimeType("2020-01-01"), "ende" to DateTimeType("2020-01-02")),
                Row("beginn" to DateTimeType("2020-01-02"), "ende" to DateTimeType("2020-01-01")),
            ),
            example(
                """NOTE = 'O''Neil\x"'""",
                """note = 'O\'Neil\\x"'""",
                Row("note" to StringType("""O'Neil\x""" + "\"")),
                Row("note" to StringType("other")),
            ),
        )
}
