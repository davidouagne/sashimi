package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.sql.SqlTable
import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.logging.Level

class TableResolutionTest {
    private val parser = SqlTableParser()

    @Test
    fun `alter uses preceding declarations while references prefer an exact match anywhere`() {
        val sql =
            """
            CREATE TABLE S.T (ID INT);
            ALTER TABLE T ADD PRIMARY KEY (ID);
            CREATE TABLE T (ID INT);
            CREATE TABLE C (A INT REFERENCES T (ID));
            """.trimIndent()
        val warnings =
            logMessages(Level.WARNING) {
                val (qualified, _, child) = parser.parse(sql)
                assertEquals(setOf("ID"), qualified.primaryKeyColumns)
                assertEquals("T", child.foreignKeys.single().targetTable)
            }
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `qualified names resolve to plain declarations but distinct schemas stay distinct`() {
        val sql =
            """
            COMMENT ON TABLE S.T IS 'parent';
            COMMENT ON COLUMN S.T.ID IS 'identifier';
            CREATE TABLE T (ID INT);
            CREATE TABLE "s"."U" (ID INT);
            CREATE TABLE C (A INT REFERENCES S.T (ID), B INT REFERENCES S.U (ID));
            """.trimIndent()
        val (parent, _, child) = parser.parse(sql)
        assertEquals("parent", parent.comment)
        assertEquals("identifier", parent.columns.single().comment)
        assertEquals(listOf("T", "S.U"), child.foreignKeys.map { it.targetTable })
    }

    @Test
    fun `a forward reference uses the declared name and reports the resolution once`() {
        val sql = "CREATE TABLE C (A INT REFERENCES t (ID)); CREATE TABLE S.T (ID INT);"
        val messages =
            logMessages(Level.FINE) {
                val child = parser.parse(sql).first()
                val fk = child.foreignKeys.single()
                assertEquals("S.T", fk.targetTable)
            }
        assertEquals(listOf("Table name 'T' resolved to S.T"), messages)
    }

    @Test
    fun `each issue row resolves across schema qualification without a warning`() {
        val rows =
            listOf(
                "CREATE TABLE S.T (ID INT); CREATE TABLE C (A INT REFERENCES T (ID));" to { tables: List<SqlTable> ->
                    assertEquals(
                        "S.T",
                        tables
                            .last()
                            .foreignKeys
                            .single()
                            .targetTable,
                    )
                },
                "CREATE TABLE T (ID INT); CREATE TABLE C (A INT REFERENCES S.T (ID));" to { tables: List<SqlTable> ->
                    assertEquals(
                        "T",
                        tables
                            .last()
                            .foreignKeys
                            .single()
                            .targetTable,
                    )
                },
                "CREATE TABLE S.T (ID INT); ALTER TABLE T ADD PRIMARY KEY (ID);" to { tables: List<SqlTable> ->
                    assertEquals(setOf("ID"), tables.single().primaryKeyColumns)
                },
                "CREATE TABLE S.T (ID INT); COMMENT ON TABLE T IS 'parent';" to { tables: List<SqlTable> ->
                    assertEquals("parent", tables.single().comment)
                },
            )
        for ((sql, check) in rows) {
            val warnings = logMessages(Level.WARNING) { check(parser.parse(sql)) }
            assertEquals(emptyList<String>(), warnings, sql)
        }
    }

    @Test
    fun `the last name part follows the quoting rule`() {
        fun target(declaration: String): String {
            val sql = "CREATE TABLE $declaration (ID INT); CREATE TABLE C (A INT REFERENCES S.T (ID));"
            return parser
                .parse(sql)
                .last()
                .foreignKeys
                .single()
                .targetTable
        }
        assertEquals("T", target("\"T\""))
        assertEquals("T", target("t"))
        assertEquals("S.T", target("\"t\""))
    }

    @Test
    fun `an ambiguous name is reported once however often it is used`() {
        val sql =
            """
            CREATE TABLE S1.T (ID INT);
            CREATE TABLE S2.T (ID INT);
            CREATE TABLE C (A INT REFERENCES T (ID), B INT REFERENCES T (ID));
            COMMENT ON TABLE T IS 'which one?';
            ALTER TABLE T ADD UNIQUE (ID);
            """.trimIndent()
        val warnings =
            logMessages(Level.WARNING) {
                val tables = parser.parse(sql)
                val child = tables.last()
                assertTrue(child.foreignKeys.all { it.targetTable == "T" && it.ambiguousTarget })
                assertTrue(tables.all { it.comment == null && it.uniqueKeys.isEmpty() })
            }
        assertEquals(listOf("Table name 'T' is ambiguous: S1.T, S2.T"), warnings)
    }
}
