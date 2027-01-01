package fr.aphp.sashimi.domain.mapping

import fr.aphp.sashimi.adapter.fsh.FshWriter
import fr.aphp.sashimi.adapter.jooq.SqlTableParser
import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.logging.Level

class DocumentaryCheckTest {
    private val source = StructureDefinitionMapper::class.java

    @TestFactory
    fun exclusions() =
        listOf(
            documentary("TRUNC(D) = D", "function TRUNC"),
            documentary("N > 1 AND UPPER(V) = 'J'", "function UPPER"),
            documentary("P IS NOT NULL", "foreign key column P"),
            documentary("MISSING = 0", "unknown column MISSING"),
            documentary("V LIKE 'x%'", "LIKE"),
            documentary("N IN (1, NULL)", "NULL literal"),
            documentary("D < TS", "incompatible types date and dateTime"),
            documentary("D < TZ", "incompatible types date and dateTime"),
            documentary("V = TZ", "incompatible types string and dateTime"),
            documentary("TZ > TIMESTAMP '2020-01-01 00:00:00'", "unsupported literal"),
            documentary("C IN ('ABC', 'AB')", "CHAR(3) literal length"),
            documentary("NC = 'AB'", "literal length"),
            documentary("OTHER.N > 1", "unknown column"),
            documentary("N + 1 > 0", "arithmetic"),
            documentary("N = NULL", "NULL literal"),
            documentary("V = ''", "NULL literal", "ORACLE"),
            documentary("D > DATE '2020-01-01'", "unsupported literal"),
            documentary("N IN (SELECT ID FROM OTHER)", "subquery"),
            documentary("N = CASE WHEN N = 1 THEN 1 ELSE 2 END", "CASE"),
            documentary("V = 'J'", "MYSQL string comparison", "MYSQL"),
            documentary("V IN ('J', 'N')", "MYSQL string comparison", "MYSQL"),
            documentary("V BETWEEN 'A' AND 'Z'", "MYSQL string comparison", "MYSQL"),
        )

    private fun documentary(
        condition: String,
        reason: String,
        dialect: String = "DEFAULT",
    ) = dynamicTest("$dialect $condition") {
        val sql =
            """
            CREATE TABLE T (
                N INT, P INT, V VARCHAR(10), C CHAR(3), NC NCHAR(3), D DATE, TS TIMESTAMP,
                TZ TIMESTAMP WITH TIME ZONE,
                FOREIGN KEY (P) REFERENCES OTHER(ID),
                CONSTRAINT CK CHECK ($condition)
            );
            """.trimIndent()
        val tables = SqlTableParser().parse(sql, dialect)
        val messages =
            logMessages(Level.FINE, source) {
                val model = StructureDefinitionMapper().map(tables).successes.single()
                val output = FshWriter().write(model)
                val expected = "ck\nDescription: \"$condition\"\nSeverity: #warning\n\n"
                assertEquals(expected, output.substringAfter("Invariant: "))
            }
        assertTrue(reason in messages.single(), messages.toString())
    }

    @Test
    fun `one summary covers every table without warnings`() {
        val sql = "CREATE TABLE A (X INT CHECK (X > 0)); CREATE TABLE B (Y INT CHECK (Y + 1 > 0));"
        val warnings =
            logMessages(Level.WARNING, source) {
                val tables = SqlTableParser().parse(sql)
                val info = logMessages(Level.INFO, source) { StructureDefinitionMapper().map(tables) }
                assertEquals(listOf("1 of 2 CHECK constraints translated to FHIRPath"), info)
            }
        assertTrue(warnings.isEmpty(), warnings.toString())
    }
}
