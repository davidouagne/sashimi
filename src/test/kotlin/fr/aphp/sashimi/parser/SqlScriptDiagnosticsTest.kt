package fr.aphp.sashimi.parser

import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.logging.Level

/** How a whole DDL script is split, cleaned and reported, statement by statement. */
class SqlScriptDiagnosticsTest {
    private val parser = SqlTableParser()

    @Test
    fun `one warning lists only distinct physical clauses across statements`() {
        val parser = parser
        val clean =
            """
            CREATE TABLE T ("LOGGING" INT, note VARCHAR(40) CHECK (note <> 'VALIDATE; LOGGING'));
            -- NORELY; ENABLE
            COMMENT ON TABLE T IS 'don''t split; LOGGING';
            /* TABLESPACE X; VALIDATE */
            """.trimIndent()
        val exported =
            """
            CREATE TABLE A (id INT NOT NULL disable novalidate, PRIMARY KEY (id) USING INDEX "S".IX RELY) NOLOGGING;
            CREATE INDEX IX2 ON A(id) TABLESPACE "DATA" LOGGING;
            CREATE TABLE B (id INT) LOGGING;
            """.trimIndent()
        val warnings = logMessages(Level.WARNING) { assertEquals(3, parser.parse(clean + exported).size) }
        assertEquals(
            listOf(
                "Ignored Oracle physical clauses: DISABLE, LOGGING, NOLOGGING, NOVALIDATE, " +
                    "RELY, TABLESPACE, USING INDEX",
            ),
            warnings,
        )
        val noWarnings =
            logMessages(Level.WARNING) {
                val table = parser.parse(clean).single()
                assertEquals("LOGGING", table.columns.first().name)
                assertEquals("don't split; LOGGING", table.comment)
                assertTrue("VALIDATE; LOGGING" in table.checks.single().conditionText)
            }
        assertTrue(noWarnings.isEmpty())
    }

    @Test
    fun `state keywords in index expressions are identifiers`() {
        val sql = "CREATE TABLE T (id INT, enable INT); CREATE INDEX ix ON T (id + enable);"
        val warnings = logMessages(Level.WARNING) { parser.parse(sql) }
        assertTrue(warnings.isEmpty(), warnings.toString())
    }

    @Test
    fun `rejected indexes and column comments identify their table`() {
        val sql = "CREATE INDEX IX ON T (id, ) PCTFREE 10; COMMENT ON COLUMN S.T.id IS ;"
        val errors = logMessages(Level.SEVERE) { parser.parse(sql) }
        assertEquals(2, errors.size, errors.toString())
        assertTrue("for table T skipped" in errors.first(), errors.first())
        assertTrue("PCTFREE 10" in errors.first(), errors.first())
        assertTrue("for table S.T skipped" in errors.last(), errors.last())
    }

    @Test
    fun `an Oracle quoted literal with an apostrophe stays in one statement`() {
        val sql = "COMMENT ON TABLE T IS q'[l'été; suite]'; CREATE TABLE T (id INT);"
        val errors =
            logMessages(Level.SEVERE) {
                assertEquals("T", parser.parse(sql, "ORACLE").single().name)
            }
        // jOOQ may reject the Oracle literal, but its contents must never become another statement.
        assertTrue(errors.size <= 1, errors.toString())
    }

    @Test
    fun `USING INDEX does not consume an unquoted constraint state as a name`() {
        val sql = "CREATE TABLE T (id INT, PRIMARY KEY (id) USING INDEX ENABLE);"
        val warnings =
            logMessages(Level.WARNING) {
                val table = parser.parse(sql).single()
                assertEquals(setOf("ID"), table.primaryKeyColumns)
            }
        assertEquals(listOf("Ignored Oracle physical clauses: ENABLE, USING INDEX"), warnings)
    }

    @Test
    fun `USING INDEX accepts attributes and quoted state names`() {
        val parser = parser
        val prefix = "CREATE TABLE T (id INT, PRIMARY KEY (id) USING INDEX"
        for (option in listOf("""TABLESPACE "DATA"""", "MAXTRANS 255")) {
            val warnings = logMessages(Level.WARNING) { assertEquals(1, parser.parse("$prefix $option);").size) }
            assertEquals(listOf("Ignored Oracle physical clauses: USING INDEX"), warnings)
        }
        val quoted = logMessages(Level.WARNING) { assertEquals(1, parser.parse("""$prefix "ENABLE");""").size) }
        assertEquals(listOf("Ignored Oracle physical clauses: USING INDEX"), quoted)
    }

    @Test
    fun `a MySQL inline index name is not a constraint state`() {
        val sql = "CREATE TABLE T (id INT, INDEX enable (id));"
        val warnings = logMessages(Level.WARNING) { parser.parse(sql, "MYSQL") }
        assertTrue(warnings.isEmpty(), warnings.toString())
    }

    @Test
    fun `duplicate ALTER primary keys keep the first and preserve sibling constraints`() {
        val sql =
            """
            CREATE TABLE a (id INT, code INT, PRIMARY KEY (id));
            ALTER TABLE a ADD (CONSTRAINT second_pk PRIMARY KEY (code), CONSTRAINT uq UNIQUE (code));
            CREATE TABLE b (id INT, code INT);
            ALTER TABLE b ADD PRIMARY KEY (id);
            ALTER TABLE b ADD PRIMARY KEY (code);
            """.trimIndent()
        val warnings =
            logMessages(Level.WARNING) {
                val result = parser.parseWithDiagnostics(sql)
                assertFalse(result.hasSkippedStatements)
                assertEquals(listOf(setOf("ID"), setOf("ID")), result.tables.map { it.primaryKeyColumns })
                val first = result.tables.first()
                assertEquals("UQ", first.uniqueKeys.single().name)
            }
        assertEquals(2, warnings.size)
        assertTrue("'A'" in warnings[0] && "'B'" in warnings[1])
    }

    @Test
    fun `conditional ALTER warns once for the actual missing table`() {
        val sql = "ALTER TABLE IF EXISTS t ADD UNIQUE (x), ADD UNIQUE (y);"
        val warnings =
            logMessages(Level.WARNING) {
                val result = parser.parseWithDiagnostics(sql, "POSTGRES")
                assertFalse(result.hasSkippedStatements)
                assertTrue(result.tables.isEmpty())
            }
        assertEquals(1, warnings.size)
        assertTrue("'t'" in warnings.single() && "UNIQUE" in warnings.single(), warnings.toString())
    }

    @Test
    fun `a failed conditional ALTER reports the original line after a multiline separator`() {
        val sql =
            """
            CREATE TABLE t (x INT, y INT);
            ALTER TABLE IF EXISTS ONLY t ADD UNIQUE (x)
                , ADD CONSTRAINT CHECK (y > );
            """.trimIndent()
        val errors =
            logMessages(Level.SEVERE) {
                val result = parser.parseWithDiagnostics(sql, "POSTGRES")
                assertTrue(result.hasSkippedStatements)
                val table = result.tables.single()
                assertTrue(table.uniqueKeys.isEmpty())
            }
        val error = errors.single()
        assertTrue("for table t skipped" in error && "[3:" in error, error)
    }

    @Test
    fun `a rejected temporary table reports its name after IF NOT EXISTS`() {
        val sql = "CREATE TEMPORARY TABLE IF NOT EXISTS temp_t (id INT ???);"
        val errors = logMessages(Level.SEVERE) { parser.parse(sql) }
        assertTrue("for table temp_t skipped" in errors.single(), errors.toString())
    }
}
