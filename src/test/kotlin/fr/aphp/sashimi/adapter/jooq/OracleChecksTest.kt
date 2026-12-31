package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.sql.CheckCondition
import fr.aphp.sashimi.domain.sql.SqlTable
import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.logging.Level

/** A CHECK condition that jOOQ cannot read never costs an Oracle table (ADR-0008). */
class OracleChecksTest {
    private val parser = SqlTableParser()

    private fun read(sql: String): SqlTable {
        val result = parser.parseWithDiagnostics(sql, "ORACLE")
        assertFalse(result.hasSkippedStatements, sql)
        return result.tables.single()
    }

    @TestFactory
    fun `a condition jOOQ cannot read is kept word for word`() =
        listOf(
            "REGEXP_LIKE(A, '^[A-Z]+$', 'i')",
            "A IS JSON (STRICT)",
            "SYS_CONTEXT('USERENV', 'DB_NAME') <> A",
            "PKG.F(A) = 1",
            "REGEXP_COUNT(A, q'[it's (]') = 0",
            "A IS NOT NULL AND REGEXP_COUNT(A, 'x') = 1",
        ).map { condition ->
            dynamicTest(condition) {
                val inline = "CREATE TABLE T (A VARCHAR2(9) CHECK ($condition) NOT NULL ENABLE, B INT);"
                val columns = "CREATE TABLE T (A VARCHAR2(9) NOT NULL, B INT"
                val named = "$columns, CONSTRAINT CK CHECK ($condition) ENABLE);"
                val added = "$columns); ALTER TABLE T ADD CONSTRAINT CK CHECK ($condition);"
                for (sql in listOf(inline, named, added)) {
                    val table = read(sql)
                    val check = table.checks.single()
                    assertEquals(condition, check.sourceText, sql)
                    assertEquals(condition, check.conditionText, sql)
                    assertTrue(check.condition is CheckCondition.Unsupported, sql)
                    assertEquals(listOf("A", "B"), table.columns.map { it.name }, sql)
                    assertFalse(table.columns.first().nullable, sql)
                    assertEquals(emptySet<String>(), table.notNullColumns, sql)
                }
            }
        }

    @Test
    fun `a condition jOOQ reads is still understood next to one it cannot read`() {
        val sql =
            """
            CREATE TABLE T (
                CHECK (F(A) = 1), A INT CHECK (A > 0), CHECK (G(A) = 2),
                B INT CHECK (B IS NOT NULL), CHECK (A IN (1, 2))
            );
            """.trimIndent()
        val table = read(sql)
        assertEquals(
            listOf("F(A) = 1", "A > 0", "G(A) = 2", "B IS NOT NULL", "A IN (1, 2)").sorted(),
            table.checks.map { it.sourceText.orEmpty() }.sorted(),
        )
        for (check in table.checks) {
            val opaque = check.sourceText.orEmpty().first() in "FG"
            assertEquals(opaque, check.condition is CheckCondition.Unsupported, check.toString())
        }
        assertEquals(setOf("B"), table.notNullColumns)
    }

    @Test
    fun `a CHECK without a condition still skips the table`() {
        val errors =
            logMessages(Level.SEVERE) {
                val result = parser.parseWithDiagnostics("CREATE TABLE T (A INT CHECK ());", "ORACLE")
                assertTrue(result.hasSkippedStatements)
            }
        assertEquals(1, errors.size)
    }

    @Test
    fun `other dialects still reject what they cannot read`() {
        val sql = "CREATE TABLE T (A INT CHECK (F(A) = 1));"
        for (dialect in listOf("DEFAULT", "POSTGRES", "MYSQL")) {
            assertTrue(parser.parseWithDiagnostics(sql, dialect).hasSkippedStatements, dialect)
        }
    }
}
