package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.logMessages
import org.jooq.impl.DSL
import org.jooq.impl.QOM
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.logging.Level

class SqlCommentsTest {
    private val parser = DSL.using(org.jooq.SQLDialect.DEFAULT).parser()

    private val sqlParser = SqlTableParser()

    private fun comment(sql: String) = parser.parseQuery(sql) as QOM.CommentOn

    @Test
    fun `a comment whose spelling was not found is still attached and warned under its jOOQ name`() {
        val comments = SqlComments()
        comments.add(comment("COMMENT ON TABLE T IS 'kept'"), spelling = null, offset = 0)
        comments.add(comment("COMMENT ON TABLE OTHER IS 'unused'"), spelling = null, offset = 0)

        assertEquals("kept", comments.attachToTable(parser.parseName("T")))
        val warnings = mutableListOf<String>()
        comments.warnUnused(emptySet()) { _, message -> warnings.add(message) }
        assertEquals(listOf("COMMENT ON TABLE OTHER matches no table: ignored"), warnings)
    }

    @Test
    fun `bracketed comment names retain their spelling and jOOQ matching`() {
        val sql = "CREATE TABLE T (A INT); COMMENT ON TABLE [T] IS 'kept'; COMMENT ON TABLE [My  Missing] IS 'unused';"
        val warnings = logMessages(Level.WARNING) { assertEquals("kept", sqlParser.parse(sql).single().comment) }
        assertEquals(
            listOf("Knowledge Loss at [1:57]: COMMENT ON TABLE [My  Missing] matches no table: ignored"),
            warnings,
        )
    }

    @Test
    fun `orphan comments warn once per statement in source order using the original spelling`() {
        val sql =
            """
            COMMENT ON COLUMN os_kern."T".Endee IS 'typo';
            COMMENT ON TABLE OS_KERN.OTHER IS 'missing';
            COMMENT ON TABLE OS_KERN.OTHER IS 'missing again';
            COMMENT ON COLUMN MISSING.ENDE IS 'unqualified';
            CREATE TABLE OS_KERN.T (ENDE DATE);
            """.trimIndent()
        val warnings = logMessages(Level.WARNING) { assertEquals(1, sqlParser.parse(sql).size) }
        assertEquals(
            listOf(
                """Knowledge Loss at [1:1]: COMMENT ON COLUMN os_kern."T".Endee matches no column: ignored""",
                "Knowledge Loss at [2:1]: COMMENT ON TABLE OS_KERN.OTHER matches no table: ignored",
                "Knowledge Loss at [3:1]: COMMENT ON TABLE OS_KERN.OTHER matches no table: ignored",
                "Knowledge Loss at [4:1]: COMMENT ON COLUMN MISSING.ENDE matches no table: ignored",
            ),
            warnings,
        )
    }

    @Test
    fun `blank comments views and skipped tables do not warn`() {
        val sql =
            """
            CREATE TABLE T (A INT);
            COMMENT ON COLUMN T.A IS 'kept';
            COMMENT ON COLUMN T.A IS ' ';
            COMMENT ON TABLE MISSING IS '';
            COMMENT ON COLUMN OTHER.A IS '   ';
            COMMENT ON VIEW V IS 'view';
            CREATE TABLE S.BROKEN (A ???);
            COMMENT ON TABLE "S".broken IS 'missing';
            COMMENT ON COLUMN S.BROKEN.A IS 'missing';
            """.trimIndent()
        val warnings =
            logMessages(Level.WARNING) {
                val result = sqlParser.parseWithDiagnostics(sql)
                assertEquals(setOf("S.BROKEN"), result.skippedTables)
                val table = result.tables.single()
                assertEquals("kept", table.columns.single().comment)
            }
        assertTrue(warnings.isEmpty(), warnings.toString())
    }
}
