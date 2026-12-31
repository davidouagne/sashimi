package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.application.ParseResult
import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.util.logging.Level

/** Each Knowledge Loss gives one warning with its location, and Physical Details one INFO line per file. */
class KnowledgeLossTest {
    private class Outcome(
        val result: ParseResult,
        val losses: List<String>,
        val info: List<String>,
    )

    private fun parse(
        sql: String,
        dialect: String = "DEFAULT",
    ): Outcome {
        lateinit var result: ParseResult
        lateinit var info: List<String>
        val warnings =
            logMessages(Level.WARNING) {
                info = logMessages(Level.INFO) { result = SqlTableParser().parseWithDiagnostics(sql, dialect) }
            }
        assertFalse(result.hasSkippedStatements)
        return Outcome(result, warnings.map { it.removePrefix("Knowledge Loss at ") }, info)
    }

    private fun assertActions(
        actions: String,
        vararg losses: String,
        physical: String? = null,
    ) {
        for (dialect in listOf("DEFAULT", "ORACLE", "POSTGRES", "MYSQL")) {
            val outcome = parse("CREATE TABLE T (A INT, B INT);\nALTER TABLE T $actions;", dialect)
            assertEquals(losses.map { "$it is not transcribed" }, outcome.losses, "$dialect: $actions")
            assertEquals(listOfNotNull(physical?.let { "Ignored Physical Details: $it" }), outcome.info, actions)
        }
    }

    @Test
    fun `each ALTER TABLE action that changes Data Knowledge is a loss`() {
        assertActions("ADD C INT", "[2:15]: ALTER TABLE T ADD C")
        assertActions("ADD COLUMN IF NOT EXISTS C INT", "[2:15]: ALTER TABLE T ADD COLUMN C")
        assertActions("ADD (C INT, D INT)", "[2:20]: ALTER TABLE T ADD C", "[2:27]: ALTER TABLE T ADD D")
        assertActions("MODIFY (\"A\" NOT NULL ENABLE)", "[2:23]: ALTER TABLE T MODIFY \"A\"")
        assertActions("DROP COLUMN A CASCADE", "[2:15]: ALTER TABLE T DROP COLUMN A")
        assertActions("DROP PRIMARY KEY", "[2:15]: ALTER TABLE T DROP PRIMARY KEY")
        assertActions("RENAME TO U", "[2:15]: ALTER TABLE T RENAME TO U")
        assertActions("ALTER COLUMN A SET DEFAULT 'secret'", "[2:15]: ALTER TABLE T ALTER COLUMN A")
        assertActions("CHANGE A C INT", "[2:15]: ALTER TABLE T CHANGE A")
        assertActions("COMMENT = 'secret'", "[2:15]: ALTER TABLE T COMMENT")
        assertActions("INHERIT P", "[2:15]: ALTER TABLE T INHERIT P")
        assertActions("NO INHERIT P", "[2:15]: ALTER TABLE T NO INHERIT P")
        assertActions("SET SCHEMA S", "[2:15]: ALTER TABLE T SET SCHEMA S")
        assertActions("SET UNUSED (A)", "[2:15]: ALTER TABLE T SET UNUSED")
        assertActions("MODIFY STORAGE NOT NULL", "[2:15]: ALTER TABLE T MODIFY STORAGE")
    }

    @Test
    fun `ALTER TABLE actions without a separator are all reported`() {
        assertActions(
            "ADD (C INT) MODIFY (A NOT NULL) DROP COLUMN B",
            "[2:20]: ALTER TABLE T ADD C",
            "[2:35]: ALTER TABLE T MODIFY A",
            "[2:47]: ALTER TABLE T DROP COLUMN B",
        )
        assertActions("ADD UNIQUE (A) ADD UNIQUE (B)", "[2:30]: ALTER TABLE T ADD UNIQUE")
        assertActions(
            "PCTFREE 10 ADD CONSTRAINT U UNIQUE (A)",
            "[2:26]: ALTER TABLE T ADD CONSTRAINT U",
            physical = "ALTER TABLE PCTFREE",
        )
        assertActions(
            "ENGINE=InnoDB COMMENT='secret'",
            "[2:29]: ALTER TABLE T COMMENT",
            physical = "ALTER TABLE ENGINE",
        )
    }

    @Test
    fun `ALTER TABLE actions on storage or states are Physical Details`() {
        assertActions("ADD PARTITION P1 VALUES LESS THAN (10)", physical = "ALTER TABLE ADD PARTITION")
        assertActions("ADD INDEX IX (A), ENGINE = InnoDB", physical = "ALTER TABLE ADD INDEX, ALTER TABLE ENGINE")
        assertActions("MODIFY CONSTRAINT C1 DISABLE", physical = "ALTER TABLE MODIFY CONSTRAINT")
        assertActions(
            "MODIFY PARTITION P1 ADD VALUES (3)",
            physical = "ALTER TABLE ADD VALUES, ALTER TABLE MODIFY PARTITION",
        )
        assertActions("SET (fillfactor = 70)", physical = "ALTER TABLE SET")
        assertActions("DROP PARTITION P1", physical = "ALTER TABLE DROP PARTITION")
        assertActions("ALTER COLUMN A SET STATISTICS 100", physical = "ALTER TABLE ALTER")
    }

    @Test
    fun `a constraint added next to a lost action is kept`() {
        val outcome = parse("CREATE TABLE T (A INT);\nALTER TABLE T ADD C INT,\n  ADD PRIMARY KEY (A), DROP COLUMN B;")
        val table = outcome.result.tables.single()
        assertEquals(setOf("A"), table.primaryKeyColumns)
        assertEquals(
            listOf(
                "[2:15]: ALTER TABLE T ADD C is not transcribed",
                "[3:24]: ALTER TABLE T DROP COLUMN B is not transcribed",
            ),
            outcome.losses,
        )
    }

    @Test
    fun `an ALTER TABLE whose table cannot be read is a loss`() {
        val outcome = parse("CREATE TABLE [T] ([A] INT);\nALTER TABLE [T] ADD PRIMARY KEY ([A]);")
        assertEquals(listOf("[2:1]: ALTER TABLE without a readable name is not transcribed"), outcome.losses)
    }

    @Test
    fun `a skipped key is located in its table`() {
        val sql =
            """
            CREATE TABLE T (
              A INT PRIMARY KEY,
              B INT REFERENCES P (ID),
              CONSTRAINT FK_X FOREIGN KEY (X) REFERENCES P (ID),
              UNIQUE (B), UNIQUE (Y)
            );
            ALTER TABLE T ADD UNIQUE (A),
              ADD CONSTRAINT FK_Z FOREIGN KEY (Z) REFERENCES P (ID);
            ALTER TABLE T
              ADD PRIMARY KEY (B);
            """.trimIndent()
        for (dialect in listOf("DEFAULT", "ORACLE", "MYSQL")) {
            val outcome = parse(sql, dialect)
            val expected =
                listOf(
                    "[4:3]: Table 'T': FOREIGN KEY FK_X skipped: unknown column X",
                    "[5:15]: Table 'T': UNIQUE skipped: unknown column Y",
                    "[8:7]: Table 'T': FOREIGN KEY FK_Z skipped: unknown column Z",
                    "[10:7]: Table 'T' already has a primary key, skipping PRIMARY KEY",
                )
            assertEquals(expected, outcome.losses, dialect)
        }
    }

    @Test
    fun `each use of an ambiguous table name is a loss`() {
        val sql =
            """
            CREATE TABLE S1.T (ID INT);
            CREATE TABLE S2.T (ID INT);
            CREATE TABLE C (
              A INT REFERENCES T (ID),
              FOREIGN KEY (A) REFERENCES T (ID));
            COMMENT ON TABLE T IS 'which one?';
            COMMENT ON TABLE T IS ' ';
            ALTER TABLE T ADD UNIQUE (ID);
            CREATE UNIQUE INDEX IX ON T (ID);
            """.trimIndent()
        val losses = listOf("[4:9]", "[5:3]", "[6:1]", "[8:1]", "[9:1]")
        assertEquals(losses.map { "$it: table name 'T' is ambiguous: S1.T, S2.T" }, parse(sql).losses)
    }

    @Test
    fun `a renamed table is a loss`() {
        val sql = "CREATE TABLE T (A INT);\nRENAME T TO U;\nRENAME TABLE T TO V;"
        assertEquals(
            listOf("[2:1]: RENAME T is not transcribed", "[3:1]: RENAME TABLE T is not transcribed"),
            parse(sql).losses,
        )
    }

    @Test
    fun `comments on a view belong to the view already reported`() {
        for (view in listOf("\"S\".\"V\"", "S.V", "`S`.`V`")) {
            val sql =
                """
                COMMENT ON COLUMN S.V.A IS 'x';
                CREATE TABLE T (A INT);
                CREATE VIEW $view AS SELECT 1 AS A;
                COMMENT ON TABLE S.V IS 'x';
                """.trimIndent()
            assertEquals(listOf("[3:1]: VIEW $view is not transcribed"), parse(sql).losses)
        }
    }

    @Test
    fun `losses are reported in the order of the file`() {
        val sql =
            """
            COMMENT ON TABLE MISSING IS 'x';
            CREATE TABLE T (A INT DEFAULT 1) TABLESPACE X;
            COMMENT ON TABLE T IS 'kept';
            COMMENT ON TABLE T IS 'again';
            CREATE DOMAIN D AS INT;
            GRANT SELECT ON T TO reader;
            """.trimIndent()
        val outcome = parse(sql)
        assertEquals(
            listOf(
                "[1:1]: COMMENT ON TABLE MISSING matches no table: ignored",
                "[2:23]: DEFAULT of column T.A is not transcribed",
                "[4:1]: duplicate COMMENT ON TABLE T: ignored",
                "[5:1]: DOMAIN D is not transcribed",
            ),
            outcome.losses,
        )
        assertEquals(listOf("Ignored Physical Details: GRANT, TABLESPACE"), outcome.info)
    }
}
