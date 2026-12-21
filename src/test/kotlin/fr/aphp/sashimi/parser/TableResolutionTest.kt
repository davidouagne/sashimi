package fr.aphp.sashimi.parser

import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.assertEquals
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
        assertEquals(listOf("Table name T resolved to S.T"), messages)
    }
}
