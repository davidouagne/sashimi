package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.application.ParseResult
import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.logging.Level

/** Which statements of a script are kept, and how the others are reported (ADR-0008). */
class StatementWhitelistTest {
    private class Outcome(
        val result: ParseResult,
        val info: List<String>,
        val warnings: List<String>,
        val errors: List<String>,
    ) {
        val tables get() = result.tables.map { it.name }
    }

    private fun parse(
        sql: String,
        dialect: String = "DEFAULT",
    ): Outcome {
        lateinit var result: ParseResult
        lateinit var info: List<String>
        lateinit var warnings: List<String>
        val errors =
            logMessages(Level.SEVERE) {
                warnings =
                    logMessages(Level.WARNING) {
                        info = logMessages(Level.INFO) { result = SqlTableParser().parseWithDiagnostics(sql, dialect) }
                    }
            }
        return Outcome(result, info, warnings, errors)
    }

    private fun assertClean(outcome: Outcome) {
        assertEquals(emptyList<String>(), outcome.errors)
        assertFalse(outcome.result.hasSkippedStatements)
    }

    @Test
    fun `statements without Data Knowledge are summarized once in every dialect`() {
        val sql =
            """
            SET search_path = public;
            CREATE TABLE T (ID INT);
            CREATE INDEX IX ON T USING gin (ID gin_trgm_ops) WHERE ID ??? 1;
            CREATE EXTENSION IF NOT EXISTS pgcrypto WITH SCHEMA public;
            GRANT SELECT ON T TO reader;
            GRANT INSERT ON T TO writer;
            ALTER TABLE T OWNER TO admin;
            ALTER SEQUENCE S OWNED BY T.ID;
            """.trimIndent()
        for (dialect in listOf("DEFAULT", "ORACLE", "POSTGRES", "MYSQL")) {
            val outcome = parse(sql, dialect)
            assertClean(outcome)
            assertEquals(1, outcome.tables.size, dialect)
            assertEquals(emptyList<String>(), outcome.warnings, dialect)
            assertEquals(
                listOf(
                    "Discarded statements without Data Knowledge: ALTER SEQUENCE, ALTER TABLE OWNER, " +
                        "CREATE EXTENSION, CREATE INDEX, GRANT, SET",
                ),
                outcome.info,
                dialect,
            )
        }
    }

    @Test
    fun `objects that carry Data Knowledge are each reported with their location`() {
        val sql =
            """
            CREATE TABLE T (ID INT);
            CREATE OR REPLACE FORCE EDITIONABLE VIEW "S"."V" ("ID") AS SELECT ID FROM T;
              CREATE SEQUENCE IF NOT EXISTS s.seq START WITH 1;
            CREATE MATERIALIZED VIEW MV AS SELECT 1;
            CREATE TYPE mood AS ENUM ('a; b', 'c');
            CREATE TRIGGER trg BEFORE INSERT ON T FOR EACH ROW EXECUTE FUNCTION f();
            COMMENT ON SCHEMA hr IS 'HR; schema';
            """.trimIndent()
        val outcome = parse(sql)
        assertClean(outcome)
        assertEquals(listOf("T"), outcome.tables)
        assertEquals(
            listOf(
                "Knowledge Loss at [2:1]: VIEW \"S\".\"V\" is not transcribed",
                "Knowledge Loss at [3:3]: SEQUENCE s.seq is not transcribed",
                "Knowledge Loss at [4:1]: MATERIALIZED VIEW MV is not transcribed",
                "Knowledge Loss at [5:1]: TYPE mood is not transcribed",
                "Knowledge Loss at [6:1]: TRIGGER trg is not transcribed",
                "Knowledge Loss at [7:1]: COMMENT ON SCHEMA hr is not transcribed",
            ),
            outcome.warnings,
        )
        assertEquals(emptyList<String>(), outcome.info)
    }

    @Test
    fun `CREATE TABLE AS SELECT is a Knowledge Loss without a skipped statement`() {
        val creations =
            listOf(
                "CREATE TABLE C AS SELECT * FROM T",
                "CREATE TABLE C (ID) TABLESPACE X AS (SELECT ID FROM T)",
                "CREATE GLOBAL TEMPORARY TABLE C AS WITH q AS (SELECT 1) SELECT * FROM q",
                "CREATE TABLE C SELECT * FROM T",
                "CREATE TABLE C AS SELECT ABS(1) PCTFREE 10",
            )
        for (create in creations) {
            val outcome = parse("CREATE TABLE T (ID INT);\n$create;\nCOMMENT ON TABLE C IS 'copy';")
            assertClean(outcome)
            assertEquals(listOf("T"), outcome.tables, create)
            assertEquals(
                listOf("Knowledge Loss at [2:1]: TABLE C is not transcribed (CREATE TABLE AS SELECT)"),
                outcome.warnings,
                create,
            )
            assertEquals(setOf("C"), outcome.result.skippedTables, create)
        }
    }

    @Test
    fun `a LOB storage clause is not a CREATE TABLE AS SELECT`() {
        val outcome = parse("CREATE TABLE T (B BLOB) LOB (B) STORE AS (TABLESPACE X);")
        assertClean(outcome)
        assertEquals(listOf("T"), outcome.tables)
    }

    @Test
    fun `the body of a PLSQL unit never counts as statements`() {
        val sql =
            """
            CREATE TABLE T (ID INT);
            CREATE OR REPLACE EDITIONABLE TRIGGER "S"."TRG" BEFORE INSERT ON T FOR EACH ROW
            DECLARE n INT;
            BEGIN
              SELECT seq.NEXTVAL INTO :new.id FROM dual;
              IF n > 1 THEN UPDATE T SET ID = 2; END IF;
            END;
            /
            ALTER TRIGGER "S"."TRG" ENABLE;
            CREATE PROCEDURE p IS
            BEGIN
              EXECUTE IMMEDIATE 'CREATE TABLE HIDDEN (ID INT)';
              COMMIT;
            END;
            /
            BEGIN
              dbms_stats.gather_table_stats('S', 'T');
              commit;
            END;
            /
            CREATE TABLE U (ID INT);
            """.trimIndent()
        val outcome = parse(sql, "ORACLE")
        assertClean(outcome)
        assertEquals(listOf("T", "U"), outcome.tables)
        assertEquals(listOf("Knowledge Loss at [2:1]: TRIGGER \"S\".\"TRG\" is not transcribed"), outcome.warnings)
        assertEquals(
            listOf("Discarded statements without Data Knowledge: ALTER TRIGGER, BEGIN, CREATE PROCEDURE"),
            outcome.info,
        )
    }

    @Test
    fun `a block without its slash does not hide the statements that follow`() {
        val sql =
            """
            CREATE TRIGGER g BEFORE INSERT ON T BEGIN x; END;
            CREATE TABLE T (ID INT);
            CREATE VIEW V AS SELECT 1;
            COMMENT ON VIEW V IS 'reported with the view';
            """.trimIndent()
        val outcome = parse(sql, "ORACLE")
        assertEquals(listOf("T"), outcome.tables)
        assertEquals(2, outcome.warnings.size, outcome.warnings.toString())
    }

    @Test
    fun `a table after an unterminated client command is kept`() {
        val sql =
            """
            SET DEFINE OFF
            SPOOL export.log
            CREATE TABLE T (ID INT);
            PROMPT constraints
            ALTER TABLE T ADD CONSTRAINT PK PRIMARY KEY (ID);
            PROMPT comments
            COMMENT ON TABLE T IS 'kept';
            """.trimIndent()
        val outcome = parse(sql, "ORACLE")
        assertClean(outcome)
        val table = outcome.result.tables.single()
        assertEquals(setOf("ID"), table.primaryKeyColumns)
        assertEquals("kept", table.comment)
        assertEquals(listOf("Discarded statements without Data Knowledge: SET"), outcome.info)
    }

    @Test
    fun `system privileges in a GRANT are not statements`() {
        val outcome = parse("GRANT CREATE SESSION,\nCREATE TABLE,\nCREATE VIEW TO u;\nGRANT\nCREATE TABLE TO v;")
        assertClean(outcome)
        assertEquals(listOf("Discarded statements without Data Knowledge: GRANT"), outcome.info)
    }

    @Test
    fun `pg_dump data and psql commands do not disturb the statements around them`() {
        val sql =
            """
            \restrict aB'c
            CREATE TABLE a (id INT);
            COPY public.a (id, note) FROM stdin;
            1	it's; CREATE TABLE fake (id INT);
            \.
            CREATE TABLE b (id INT);
            \unrestrict aB'c
            """.trimIndent()
        for (dialect in listOf("DEFAULT", "POSTGRES")) {
            val outcome = parse(sql, dialect)
            assertClean(outcome)
            assertEquals(listOf("a", "b"), outcome.tables.map { it.lowercase() }, dialect)
            assertEquals(listOf("Discarded statements without Data Knowledge: COPY"), outcome.info, dialect)
        }
    }

    @Test
    fun `an unsupported kind of table is still a skipped statement`() {
        val outcome = parse("CREATE FOREIGN TABLE F (ID INT) SERVER s;\nCREATE TABLE T (ID INT ???);")
        assertTrue(outcome.result.hasSkippedStatements)
        assertEquals(2, outcome.errors.size, outcome.errors.toString())
        assertTrue("for table F skipped" in outcome.errors.first(), outcome.errors.first())
    }

    @Test
    fun `a table without a terminator is not mistaken for the query that follows`() {
        val followers =
            listOf("CREATE VIEW V AS SELECT 1 AS X", "GRANT SELECT ON A TO r", "INSERT INTO A SELECT 1")
        for (follower in followers) {
            for (gap in listOf("\n", " ")) {
                val outcome = parse("CREATE TABLE A (ID INT)$gap$follower;\nCREATE TABLE B (ID INT);")
                assertFalse(outcome.warnings.any { "TABLE A" in it }, outcome.warnings.toString())
                assertTrue("B" in outcome.tables, follower)
                if ("INSERT" !in follower) assertEquals(listOf("A", "B"), outcome.tables, follower)
            }
        }
        val view = parse("CREATE TABLE A (ID INT)\nCREATE VIEW V AS SELECT 1;")
        assertEquals(listOf("Knowledge Loss at [2:1]: VIEW V is not transcribed"), view.warnings)
    }

    @Test
    fun `an export without any terminator keeps every table`() {
        val sql =
            """
            CREATE TABLE A (ID INT)
            CREATE TABLE B (ID INT, CHECK (ID > 0))
            ALTER TABLE A ADD CONSTRAINT PK PRIMARY KEY (ID)
            ALTER TABLE A OWNER TO x
            COMMENT ON TABLE B IS 'b'
            CREATE TABLE C (ID INT)
            """.trimIndent()
        val outcome = parse(sql, "ORACLE")
        assertClean(outcome)
        assertEquals(listOf("A", "B", "C"), outcome.tables)
        assertEquals(setOf("ID"), outcome.result.tables[0].primaryKeyColumns)
        assertEquals("b", outcome.result.tables[1].comment)
    }

    @Test
    fun `a byte order mark does not hide the first table`() {
        for (prefix in listOf("\uFEFF", "\u00A0\n")) {
            val outcome = parse("${prefix}CREATE TABLE A (ID INT);")
            assertClean(outcome)
            assertEquals(listOf("A"), outcome.tables)
        }
    }

    @Test
    fun `an apostrophe in a client message does not hide the next table`() {
        val sql =
            """
            SET DEFINE OFF
            PROMPT Creation de l'export
            CREATE TABLE A (REM INT,
            rem2 INT)
            REM the client's own remark
            CREATE TABLE B (ID INT,
            REM INT);
            COMMENT ON TABLE B IS 'b';
            """.trimIndent()
        val outcome = parse(sql, "ORACLE")
        assertClean(outcome)
        assertEquals(listOf("A", "B"), outcome.tables)
        assertEquals(listOf(2, 2), outcome.result.tables.map { it.columns.size })
    }

    @Test
    fun `PostgreSQL escape strings end at their own quote`() {
        val insert = "INSERT INTO a VALUES (E'l\\'x');"
        val outcome = parse("$insert\nCREATE TABLE b (id INT);\nCOMMENT ON TABLE b IS 'y';", "POSTGRES")
        assertClean(outcome)
        assertEquals(listOf("b"), outcome.tables)
    }

    @Test
    fun `a table hidden by an unbalanced quote or a missing separator is reported`() {
        val scripts =
            listOf(
                "INSERT INTO A VALUES ('l\\'x');\nCREATE TABLE B (ID INT);\nCOMMENT ON TABLE B IS 'y';",
                "SET x = 1 CREATE TABLE B (ID INT);",
            )
        for (sql in scripts) {
            assertEquals(
                listOf("Discarded statement at [1:1] may hide a CREATE TABLE: check its separator and quotes"),
                parse(sql).warnings,
            )
        }
    }

    @Test
    fun `tables without a column list are never discarded silently`() {
        val scripts =
            listOf(
                "SET x TO y\nCREATE TABLE B PARTITION OF A FOR VALUES IN (1);",
                "WHENEVER SQLERROR EXIT\nCREATE TABLE B OF T_TYPE;",
                "ALTER IGNORE TABLE A ADD PRIMARY KEY (ID);",
            )
        for (sql in scripts) assertTrue(parse(sql).result.hasSkippedStatements, sql)
    }

    @Test
    fun `tables declared inside a CREATE SCHEMA are kept`() {
        val outcome = parse("CREATE SCHEMA s CREATE TABLE B (ID INT);", "POSTGRES")
        assertClean(outcome)
        assertEquals(listOf("b"), outcome.tables.map { it.lowercase() })
        assertEquals(emptyList<String>(), outcome.info)
    }

    @Test
    fun `names in brackets never stop the transcription`() {
        val sql = "SET ANSI_NULLS ON\nCREATE TABLE [dbo].[A] ([ID] int);\nCREATE TABLE [dbo].[C] AS SELECT 1;"
        val outcome = parse(sql)
        assertEquals(listOf("dbo.A"), outcome.tables)
        assertEquals(1, outcome.warnings.size, outcome.warnings.toString())
    }

    @Test
    fun `a PLSQL variable named comment is not a COMMENT ON`() {
        val procedure = "CREATE PROCEDURE p IS\n x INT;\n comment VARCHAR2(10);\nBEGIN NULL; END;\n/"
        val sql = "$procedure\nCREATE TABLE T (ID INT);"
        val outcome = parse(sql, "ORACLE")
        assertClean(outcome)
        assertEquals(listOf("Discarded statements without Data Knowledge: CREATE PROCEDURE"), outcome.info)
    }

    @Test
    fun `a MySQL definer is not the created object`() {
        val outcome = parse("CREATE DEFINER=user@localhost VIEW V AS SELECT 1;", "MYSQL")
        assertEquals(listOf("Knowledge Loss at [1:1]: VIEW V is not transcribed"), outcome.warnings)
    }
}
