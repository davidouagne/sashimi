package fr.aphp.sashimi

import fr.aphp.sashimi.mapper.StructureDefinitionMapper
import fr.aphp.sashimi.parser.SqlTableParser
import fr.aphp.sashimi.writer.FshWriter
import org.jboss.logmanager.Logger
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord

class SashimiMainTest {
    private fun newCommand(
        input: File,
        output: String = "",
        dialect: String = "DEFAULT",
    ): TranscribeCommand {
        val command = TranscribeCommand()
        command.sqlTableParser = SqlTableParser()
        command.structureDefinitionMapper = StructureDefinitionMapper()
        command.fshWriter = FshWriter()
        command.input = input
        command.output = output
        command.dialect = dialect
        return command
    }

    @Test
    fun `only Oracle DATE preserves time`(
        @TempDir tempDir: File,
    ) {
        val input = File(tempDir, "schema.sql").apply { writeText("CREATE TABLE T (BEGINN DATE, TS TIMESTAMP);") }

        fun checkTypes(
            dialect: String,
            expectedType: String,
        ) {
            val output = Files.createTempDirectory(tempDir.toPath(), dialect).toFile()
            assertEquals(0, newCommand(input, output.path, dialect).call())
            val fsh = File(output, "StructureDefinition-t.fsh").readText()
            assertTrue("* beginn 0..1 $expectedType \"\"" in fsh, "$dialect: $fsh")
            assertTrue("* ts 0..1 dateTime \"\"" in fsh, "$dialect: $fsh")
        }

        checkTypes("ORACLE", "dateTime")
        checkTypes("oracle", "dateTime")
        checkTypes("DEFAULT", "date")
        checkTypes("POSTGRES", "date")
        checkTypes("MYSQL", "date")
        checkTypes("unknown", "date")
    }

    @Test
    fun `only an unknown dialect warns about falling back to DEFAULT`(
        @TempDir tempDir: File,
    ) {
        val input = File(tempDir, "schema.sql").apply { writeText("CREATE TABLE T (BEGINN DATE);") }
        val warnings =
            parserMessages(Level.WARNING) {
                for (dialect in listOf("ORACLE", "oracle", "unknown")) {
                    assertEquals(0, newCommand(input, dialect = dialect).call())
                }
            }
        assertEquals(listOf("Unknown dialect 'unknown', falling back to DEFAULT"), warnings)
    }

    private fun parserMessages(
        level: Level,
        action: () -> Unit,
    ): List<String> {
        val messages = mutableListOf<String>()
        val handler =
            object : Handler() {
                override fun publish(record: LogRecord) {
                    if (record.level.intValue() == level.intValue()) messages.add(record.message)
                }

                override fun flush() = Unit

                override fun close() = Unit
            }
        val logger = Logger.getLogger(SqlTableParser::class.java.name)
        val previousLevel = logger.level
        logger.addHandler(handler)
        try {
            logger.level = level
            action()
        } finally {
            logger.level = previousLevel
            logger.removeHandler(handler)
        }
        return messages
    }

    @Test
    fun `one warning lists only distinct physical clauses across statements`() {
        val parser = SqlTableParser()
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
        val warnings = parserMessages(Level.WARNING) { assertEquals(3, parser.parse(clean + exported).size) }
        assertEquals(
            listOf(
                "Ignored Oracle physical clauses: DISABLE, LOGGING, NOLOGGING, NOVALIDATE, " +
                    "RELY, TABLESPACE, USING INDEX",
            ),
            warnings,
        )
        val noWarnings =
            parserMessages(Level.WARNING) {
                val table = parser.parse(clean).single()
                assertEquals("LOGGING", table.columns.first().name)
                assertEquals("don't split; LOGGING", table.comment)
                assertTrue("VALIDATE; LOGGING" in table.checks.single().conditionText)
            }
        assertTrue(noWarnings.isEmpty())
    }

    @Test
    fun `a rejected statement reports its table and still writes both neighbours with comments`(
        @TempDir tempDir: File,
    ) {
        val sql =
            """
            CREATE TABLE A (id INT);
            -- comment with ; delimiter
            CREATE TABLE "S".BROKEN (id INT ???);
            COMMENT ON COLUMN A.id IS 'before; after';
            /* ; */ CREATE TABLE B (id INT);
            COMMENT ON COLUMN B.id IS 'still here';
            """.trimIndent()
        val input = File(tempDir, "schema.sql").apply { writeText(sql) }
        val errors = parserMessages(Level.SEVERE) { assertEquals(1, newCommand(input).call()) }
        val error = errors.single()
        assertTrue("BROKEN" in error && "skipped" in error && "[3:" in error, error)
        assertFalse('\n' in error)
        assertTrue("before; after" in File(tempDir, "StructureDefinition-a.fsh").readText())
        assertTrue("still here" in File(tempDir, "StructureDefinition-b.fsh").readText())
    }

    @Test
    fun `Oracle preserves the admission time in OS_KERN FALL`(
        @TempDir tempDir: File,
    ) {
        val input = File("src/test/resources/fixtures/os-kern-fall/input.sql")

        assertEquals(0, newCommand(input, tempDir.absolutePath, "ORACLE").call())
        val fsh = File(tempDir, "StructureDefinition-os-kern-fall.fsh").readText()
        assertTrue("* aufndat 0..1 dateTime \"\"" in fsh)
    }

    @Test
    fun `state keywords in index expressions are identifiers`() {
        val sql = "CREATE TABLE T (id INT, enable INT); CREATE INDEX ix ON T (id + enable);"
        val warnings = parserMessages(Level.WARNING) { SqlTableParser().parse(sql) }
        assertTrue(warnings.isEmpty(), warnings.toString())
    }

    @Test
    fun `rejected indexes and column comments identify their table`() {
        val sql = "CREATE INDEX IX ON T (id) !!!; COMMENT ON COLUMN S.T.id IS ;"
        val errors = parserMessages(Level.SEVERE) { SqlTableParser().parse(sql) }
        assertEquals(2, errors.size, errors.toString())
        assertTrue("for table T skipped" in errors.first(), errors.first())
        assertTrue("for table S.T skipped" in errors.last(), errors.last())
    }

    @Test
    fun `an Oracle quoted literal with an apostrophe stays in one statement`() {
        val sql = "COMMENT ON TABLE T IS q'[l'été; suite]'; CREATE TABLE T (id INT);"
        val errors =
            parserMessages(Level.SEVERE) {
                assertEquals("T", SqlTableParser().parse(sql, "ORACLE").single().name)
            }
        // jOOQ may reject the Oracle literal, but its contents must never become another statement.
        assertTrue(errors.size <= 1, errors.toString())
    }

    @Test
    fun `USING INDEX does not consume an unquoted constraint state as a name`() {
        val sql = "CREATE TABLE T (id INT, PRIMARY KEY (id) USING INDEX ENABLE);"
        val warnings =
            parserMessages(Level.WARNING) {
                val table = SqlTableParser().parse(sql).single()
                assertEquals(setOf("ID"), table.primaryKeyColumns)
            }
        assertEquals(listOf("Ignored Oracle physical clauses: ENABLE"), warnings)
    }

    @Test
    fun `index options are not mistaken for names but quoted keywords are names`() {
        val parser = SqlTableParser()
        val prefix = "CREATE TABLE T (id INT, PRIMARY KEY (id) USING INDEX"
        for (option in listOf("""TABLESPACE "DATA"""", "MAXTRANS 255")) {
            val warnings = parserMessages(Level.WARNING) { parser.parse("$prefix $option);") }
            assertTrue(warnings.isEmpty(), warnings.toString())
        }
        val quoted = parserMessages(Level.WARNING) { assertEquals(1, parser.parse("""$prefix "ENABLE");""").size) }
        assertEquals(listOf("Ignored Oracle physical clauses: USING INDEX"), quoted)
    }

    @Test
    fun `a MySQL inline index name is not a constraint state`() {
        val sql = "CREATE TABLE T (id INT, INDEX enable (id));"
        val warnings = parserMessages(Level.WARNING) { SqlTableParser().parse(sql, "MYSQL") }
        assertTrue(warnings.isEmpty(), warnings.toString())
    }

    @Test
    fun `missing and premature ALTERs warn once each without failing transcription`(
        @TempDir tempDir: File,
    ) {
        val sql =
            """
            ALTER TABLE missing ADD CONSTRAINT fk_missing FOREIGN KEY (id) REFERENCES t(id);
            ALTER TABLE t ADD CONSTRAINT early UNIQUE (id);
            CREATE TABLE t (id INT);
            ALTER TABLE t ADD CONSTRAINT pk PRIMARY KEY (id);
            CREATE TABLE other_table (id INT);
            """.trimIndent()
        val input = File(tempDir, "schema.sql").apply { writeText(sql) }
        val warnings = parserMessages(Level.WARNING) { assertEquals(0, newCommand(input).call()) }
        assertEquals(2, warnings.size)
        assertTrue("'MISSING'" in warnings[0] && "FK_MISSING" in warnings[0])
        assertTrue("'T'" in warnings[1] && "EARLY" in warnings[1])
        val output = File(tempDir, "StructureDefinition-t.fsh").readText()
        assertTrue("isPrimaryKey = true" in output)
        assertFalse("uniqueKeyName" in output)
        assertTrue(File(tempDir, "StructureDefinition-other-table.fsh").exists())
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
            parserMessages(Level.WARNING) {
                val result = SqlTableParser().parseWithDiagnostics(sql)
                assertFalse(result.hasSkippedStatements)
                assertEquals(listOf(setOf("ID"), setOf("ID")), result.tables.map { it.primaryKeyColumns })
                val first = result.tables.first()
                assertEquals("UQ", first.uniqueKeys.single().name)
            }
        assertEquals(2, warnings.size)
        assertTrue("'A'" in warnings[0] && "'B'" in warnings[1])
    }

    @Test
    fun `comma separated ADDs preserve keys and nested commas without failing transcription`(
        @TempDir tempDir: File,
    ) {
        val sql =
            """
            CREATE TABLE t (x INT, y INT, z INT);
            ALTER TABLE t ADD CONSTRAINT a UNIQUE (x, y),
                ADD CONSTRAINT ck CHECK (x IN (1, 2)),
                ADD CONSTRAINT b UNIQUE (z);
            """.trimIndent()
        val input = File(tempDir, "schema.sql").apply { writeText(sql) }
        assertEquals(0, newCommand(input).call())
        val fsh = File(tempDir, "StructureDefinition-t.fsh").readText()
        assertTrue("x.uniqueKeyName = \"A\"" in fsh)
        assertTrue("z.uniqueKeyName = \"B\"" in fsh)
        assertTrue("* obeys ck" in fsh)
    }

    @Test
    fun `conditional ALTER warns once for the actual missing table`() {
        val sql = "ALTER TABLE IF EXISTS t ADD UNIQUE (x), ADD UNIQUE (y);"
        val warnings =
            parserMessages(Level.WARNING) {
                val result = SqlTableParser().parseWithDiagnostics(sql, "POSTGRES")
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
            parserMessages(Level.SEVERE) {
                val result = SqlTableParser().parseWithDiagnostics(sql, "POSTGRES")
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
        val errors = parserMessages(Level.SEVERE) { SqlTableParser().parse(sql) }
        assertTrue("for table temp_t skipped" in errors.single(), errors.toString())
    }

    private val simpleDdl =
        """
        CREATE TABLE patient_record (
            id         UUID        NOT NULL,
            last_name  VARCHAR(255) NOT NULL,
            CONSTRAINT pk_patient PRIMARY KEY (id)
        );
        """.trimIndent()

    @Test
    fun `returns non-zero exit code when input file is missing`(
        @TempDir tempDir: File,
    ) {
        val missing = File(tempDir, "does-not-exist.sql")

        val exitCode = newCommand(missing).call()

        assertNotEquals(0, exitCode)
    }

    @Test
    fun `returns non-zero exit code when no StructureDefinition is produced`(
        @TempDir tempDir: File,
    ) {
        val emptyDdl = File(tempDir, "empty.sql").apply { writeText("-- no CREATE TABLE here\n") }

        val exitCode = newCommand(emptyDdl).call()

        assertNotEquals(0, exitCode)
    }

    @Test
    fun `returns zero and writes to the input file's directory by default`(
        @TempDir tempDir: File,
    ) {
        val input = File(tempDir, "schema.sql").apply { writeText(simpleDdl) }

        val exitCode = newCommand(input).call()

        assertEquals(0, exitCode)
        assertTrue(File(tempDir, "StructureDefinition-patient-record.fsh").exists())
    }

    @Test
    fun `returns non-zero exit code and logs cleanly when two CHECK constraints collide`(
        @TempDir tempDir: File,
    ) {
        val collidingDdl =
            """
            CREATE TABLE t (
                a INT,
                CHECK (a > 0),
                CHECK (a > 0)
            );
            """.trimIndent()
        val input = File(tempDir, "colliding.sql").apply { writeText(collidingDdl) }

        val exitCode = newCommand(input).call()

        assertNotEquals(0, exitCode)
        assertFalse(File(tempDir, "StructureDefinition-t.fsh").exists())
    }

    @Test
    fun `returns non-zero exit code and writes nothing when two tables normalize to the same sdId`(
        @TempDir tempDir: File,
    ) {
        val collidingDdl =
            """
            CREATE TABLE os.kern_fall (
                id UUID NOT NULL,
                CONSTRAINT pk_a PRIMARY KEY (id)
            );
            CREATE TABLE os_kern.fall (
                id UUID NOT NULL,
                CONSTRAINT pk_b PRIMARY KEY (id)
            );
            """.trimIndent()
        val input = File(tempDir, "colliding-sdid.sql").apply { writeText(collidingDdl) }

        val exitCode = newCommand(input).call()

        assertNotEquals(0, exitCode)
        assertFalse(File(tempDir, "StructureDefinition-os-kern-fall.fsh").exists())
    }

    @Test
    fun `returns non-zero exit code when two UNIQUE keys resolve to the same name`(
        @TempDir tempDir: File,
    ) {
        val collidingDdl =
            """
            CREATE TABLE t (
                code   VARCHAR(10),
                other  VARCHAR(10),
                CONSTRAINT "uq-code" UNIQUE (other),
                UNIQUE (code)
            );
            """.trimIndent()
        val input = File(tempDir, "colliding-unique.sql").apply { writeText(collidingDdl) }

        val exitCode = newCommand(input).call()

        assertNotEquals(0, exitCode)
        assertFalse(File(tempDir, "StructureDefinition-t.fsh").exists())
    }

    @Test
    fun `writes the tables that map cleanly and skips only the one that fails`(
        @TempDir tempDir: File,
    ) {
        // See ticket #16: a multi-table batch is no longer all-or-nothing. "bad" has two colliding
        // CHECK constraints and is skipped; "good" does not depend on "bad" and must still be written.
        val mixedDdl =
            """
            CREATE TABLE bad (
                a INT,
                CHECK (a > 0),
                CHECK (a > 0)
            );
            CREATE TABLE good (
                id UUID NOT NULL,
                CONSTRAINT pk_good PRIMARY KEY (id)
            );
            """.trimIndent()
        val input = File(tempDir, "mixed.sql").apply { writeText(mixedDdl) }

        val exitCode = newCommand(input).call()

        assertNotEquals(0, exitCode, "A failing table must taint the exit code even if others succeed")
        assertFalse(File(tempDir, "StructureDefinition-bad.fsh").exists())
        assertTrue(File(tempDir, "StructureDefinition-good.fsh").exists())
    }

    @Test
    fun `writes to the explicit output directory when provided`(
        @TempDir tempDir: File,
    ) {
        val input = File(tempDir, "schema.sql").apply { writeText(simpleDdl) }
        val outputDir = File(tempDir, "out").apply { mkdirs() }

        val exitCode = newCommand(input, output = outputDir.absolutePath).call()

        assertEquals(0, exitCode)
        assertTrue(File(outputDir, "StructureDefinition-patient-record.fsh").exists())
        assertFalse(File(tempDir, "StructureDefinition-patient-record.fsh").exists())
    }
}
