package fr.aphp.sashimi.adapter.cli

import fr.aphp.sashimi.adapter.fsh.FshFileStore
import fr.aphp.sashimi.adapter.fsh.FshWriter
import fr.aphp.sashimi.adapter.jooq.SqlTableParser
import fr.aphp.sashimi.application.TranscribeDdl
import fr.aphp.sashimi.domain.mapping.StructureDefinitionMapper
import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.util.logging.Level

class SashimiMainTest {
    @Test
    fun `unused comments leave the exit code and generated FSH unchanged`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql")
        input.writeText("CREATE TABLE T (A INT); COMMENT ON COLUMN T.A IS 'first';")
        val output = File(dir, "StructureDefinition-t.fsh")
        assertEquals(0, newCommand(input).call())
        val expected = output.readText()
        assertTrue("first" in expected)
        input.appendText("COMMENT ON COLUMN T.A IS 'later'; COMMENT ON TABLE OTHER IS 'unused';")
        assertEquals(0, newCommand(input).call())
        assertEquals(expected, output.readText())
    }

    @Test
    fun `transcribe reports an invalid output path without throwing`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql").apply { writeText(simpleDdl) }
        val output = File(dir, "bad\u0000dir").path
        val command = newCommand(input, output)

        val errors = logMessages(Level.SEVERE, FshFileStore::class.java) { assertEquals(1, command.call()) }

        assertTrue(output in errors.single(), errors.toString())
    }

    @Test
    fun `transcribe reports one error when the output directory is a file`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql").apply { writeText(simpleDdl) }
        val output = File(dir, "out").apply { writeText("keep") }
        val command = newCommand(input, output.path)

        val errors = logMessages(Level.SEVERE, FshFileStore::class.java) { assertEquals(1, command.call()) }

        assertTrue(output.path in errors.single(), errors.toString())
        assertTrue("a file with that name already exists" in errors.single(), errors.toString())
        assertEquals("keep", output.readText())
        assertEquals(listOf("out", "schema.sql"), dir.list().orEmpty().sorted())
    }

    @Test
    fun `a file that cannot be written is reported and the other tables are still written`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql").apply { writeText("CREATE TABLE A (ID INT); CREATE TABLE B (ID INT);") }
        val blocked = File(dir, "StructureDefinition-a.fsh").apply { mkdir() }

        val command = newCommand(input)

        val errors = logMessages(Level.SEVERE, FshFileStore::class.java) { assertEquals(1, command.call()) }

        assertTrue(blocked.name in errors.single(), errors.toString())
        assertTrue(File(dir, "StructureDefinition-b.fsh").isFile)
    }

    @Test
    fun `transcribe creates missing output directories`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql").apply { writeText(simpleDdl) }
        val output = File(dir, "missing/nested")
        val command = picocli.CommandLine(newCommand(input))

        assertEquals(0, command.execute("-i", input.path, "-o", output.path))
        assertTrue(File(output, "StructureDefinition-patient-record.fsh").isFile)
    }

    @Test
    fun `dropped table and index attributes share one INFO line and do not fail transcription`(
        @TempDir dir: File,
    ) {
        val sql =
            """
            CREATE TABLE T (A INT, B BLOB) SEGMENT CREATION IMMEDIATE;
            CREATE TABLE U (A INT) segment creation deferred;
            CREATE TABLE V (A INT) PARTITION BY HASH (A) PARTITIONS 4;
            CREATE TABLE W (B BLOB) LOB ("B") STORE AS SECUREFILE (STORAGE(INITIAL 1) TABLESPACE "X" NOCACHE LOGGING);
            CREATE UNIQUE INDEX I ON T (A) PCTFREE 10 STORAGE(INITIAL 1) TABLESPACE "X";
            CREATE INDEX J ON U (A) PCTFREE 5;
            """.trimIndent()
        val input = File(dir, "schema.sql").apply { writeText(sql) }
        val errors =
            logMessages(Level.SEVERE) {
                val warnings =
                    logMessages(Level.WARNING) {
                        val details = logMessages(Level.INFO) { assertEquals(0, newCommand(input).call()) }
                        assertEquals(
                            listOf("Ignored Physical Details: CREATE INDEX, LOB, PARTITION, PCTFREE, SEGMENT"),
                            details,
                        )
                    }
                assertTrue(warnings.isEmpty(), warnings.toString())
            }
        assertTrue(errors.isEmpty(), errors.toString())
    }

    @Test
    fun `missing targets are generated only on request`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql")
        input.writeText("CREATE TABLE T (ID NUMBER(38,0), FOREIGN KEY (ID) REFERENCES OS_KERN.ORGAEBENE (OEBENEID));")
        val stub = File(dir, "StructureDefinition-os-kern-orgaebene.fsh")
        assertEquals(0, newCommand(input).call())
        assertFalse(stub.exists())
        val command = picocli.CommandLine(newCommand(input))
        assertEquals(0, command.execute("-i", input.path, "--stub-missing-targets"))
        val fsh = stub.readText()
        assertTrue("// Stub" in fsh)
        assertTrue("Reference(OsKernOrgaebene)" in File(dir, "StructureDefinition-t.fsh").readText())
        assertEquals(
            listOf(
                "Logical: OsKernOrgaebene",
                "Parent: Base",
                "Id: os-kern-orgaebene",
                "Title: \"OS_KERN.ORGAEBENE\"",
                "Description: \"Stub: referenced by a foreign key, not in the input DDL\"",
                "Characteristics: #can-be-target",
                "* oebeneid 1..1 decimal \"Column OEBENEID of table OS_KERN.ORGAEBENE\"",
                "* oebeneid ^definition = \"Column OEBENEID of table OS_KERN.ORGAEBENE.\"",
            ),
            fsh.lines().filterNot { it.isBlank() || it.startsWith("//") },
        )
    }

    @Test
    fun `a rejected CREATE TABLE is never replaced with a stub`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql")
        for (create in listOf("CREATE GLOBAL TEMPORARY TABLE", "CREATE OR REPLACE TABLE")) {
            input.writeText("CREATE TABLE T (ID INT REFERENCES M (ID)); $create M (ID ???);")
            val command = newCommand(input).apply { stubMissingTargets = true }
            val errors = logMessages(Level.SEVERE) { assertEquals(1, command.call()) }
            assertTrue("for table M skipped" in errors.single(), errors.toString())
            assertTrue(File(dir, "StructureDefinition-t.fsh").exists())
            assertFalse(File(dir, "StructureDefinition-m.fsh").exists(), create)
        }
    }

    @Test
    fun `a target that fails mapping gets neither a model nor a stub`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql")
        input.writeText(
            """
            CREATE TABLE T (ID INT REFERENCES M (ID));
            CREATE TABLE M (ID INT, CHECK (ID > 0), CHECK (ID > 0));
            """.trimIndent(),
        )
        assertEquals(1, newCommand(input).apply { stubMissingTargets = true }.call())
        assertTrue(File(dir, "StructureDefinition-t.fsh").exists())
        assertFalse(File(dir, "StructureDefinition-m.fsh").exists())
    }

    @Test
    fun `two tables referencing one missing table share a single stub`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql")
        input.writeText(
            """
            CREATE TABLE T (A INT, FOREIGN KEY (A) REFERENCES M (CODE));
            CREATE TABLE U (B DATE, FOREIGN KEY (B) REFERENCES M (START_DATE));
            """.trimIndent(),
        )
        assertEquals(0, newCommand(input).apply { stubMissingTargets = true }.call())
        val stubs = dir.listFiles { file -> "Stub" in file.readText() }.orEmpty()
        assertEquals(listOf("StructureDefinition-m.fsh"), stubs.map { it.name })
        assertEquals(
            listOf(
                "* code 1..1 integer \"Column CODE of table M\"",
                "* code ^definition = \"Column CODE of table M.\"",
                "* startDate 1..1 date \"Column START_DATE of table M\"",
                "* startDate ^definition = \"Column START_DATE of table M.\"",
            ),
            stubs.single().readLines().filter { it.startsWith("* ") },
        )
    }

    @Test
    fun `a reference resolved across schemas targets the declared table without a stub`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql")
        input.writeText("CREATE TABLE S.T (ID INT); CREATE TABLE C (A INT REFERENCES T (ID));")
        val warnings =
            logMessages(Level.WARNING) {
                assertEquals(0, newCommand(input).apply { stubMissingTargets = true }.call())
            }
        assertEquals(emptyList<String>(), warnings)
        assertTrue("Reference(ST)" in File(dir, "StructureDefinition-c.fsh").readText())
        assertFalse(File(dir, "StructureDefinition-t.fsh").exists())
    }

    @Test
    fun `an ambiguous reference keeps its spelling without a stub`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql")
        input.writeText(
            """
            CREATE TABLE S1.T (ID INT);
            CREATE TABLE S2.T (ID INT);
            CREATE TABLE C (A INT REFERENCES T (ID));
            """.trimIndent(),
        )
        val warnings =
            logMessages(Level.WARNING) {
                assertEquals(0, newCommand(input).apply { stubMissingTargets = true }.call())
            }
        assertEquals(listOf("Knowledge Loss at [3:23]: table name 'T' is ambiguous: S1.T, S2.T"), warnings)
        assertTrue("Reference(T)" in File(dir, "StructureDefinition-c.fsh").readText())
        assertFalse(File(dir, "StructureDefinition-t.fsh").exists())
    }

    @Test
    fun `an unknown local column is reported instead of silently dropped from the stub`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql")
        input.writeText("CREATE TABLE T (A INT, FOREIGN KEY (A, Z) REFERENCES M (ID, ID2));")
        val warnings =
            logMessages(Level.WARNING) {
                assertEquals(0, newCommand(input).apply { stubMissingTargets = true }.call())
            }
        assertEquals(listOf("Knowledge Loss at [1:24]: Table 'T': FOREIGN KEY skipped: unknown column Z"), warnings)
        assertFalse(File(dir, "StructureDefinition-m.fsh").exists())
        assertFalse(".fk" in File(dir, "StructureDefinition-t.fsh").readText())
    }

    @Test
    fun `existing files survive conflicts and only new stubs are reported`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql")
        input.writeText(
            """
            CREATE TABLE T (A INT REFERENCES M (ID), B DATE REFERENCES M (ID), C VARCHAR(8) REFERENCES M (ID),
                            D INT REFERENCES N (ID));
            """.trimIndent(),
        )
        val existing = File(dir, "StructureDefinition-n.fsh").apply { writeText("manual") }
        val info =
            logMessages(Level.INFO, FshFileStore::class.java) {
                val warnings =
                    logMessages(Level.WARNING, StructureDefinitionMapper::class.java) {
                        assertEquals(0, newCommand(input).apply { stubMissingTargets = true }.call())
                    }
                assertTrue("M.ID" in warnings.single())
            }
        assertEquals("manual", existing.readText())
        assertEquals(1, info.count { existing.name in it })
        assertEquals(1, info.count { "StructureDefinition-m.fsh" in it })
    }

    @Test
    fun `foreign key column case can differ from its declaration`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql")
        input.writeText("CREATE TABLE T (parent_id INT, FOREIGN KEY (PARENT_ID) REFERENCES M (ID));")
        assertEquals(0, newCommand(input).apply { stubMissingTargets = true }.call())
        assertTrue("* id 1..1 integer" in File(dir, "StructureDefinition-m.fsh").readText())
    }

    @Test
    fun `wrapper definitions retain escaped comments and line breaks`(
        @TempDir dir: File,
    ) {
        val input = File(dir, "schema.sql")
        input.writeText(
            """
            CREATE TABLE NOTES (ID INT PRIMARY KEY);
            COMMENT ON COLUMN NOTES.ID IS 'First "quoted" line
            Second \path';
            """.trimIndent(),
        )
        assertEquals(0, newCommand(input).call())
        val fsh = File(dir, "StructureDefinition-notes.fsh").readText()
        assertTrue("""BackboneElement "First \"quoted\" line Second \\path"""" in fsh)
        assertTrue("""* id ^definition = "First \"quoted\" line\nSecond \\path"""" in fsh)
        assertTrue("""* id.value ^definition = "Value of column ID."""" in fsh)
    }

    private fun newCommand(
        input: File,
        output: String = "",
        dialect: String = "DEFAULT",
    ): TranscribeCommand {
        val command = TranscribeCommand()
        command.transcribeDdl = TranscribeDdl(SqlTableParser(), FshFileStore(FshWriter()))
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
            assertTrue("* beginn 0..1 $expectedType " in fsh, "$dialect: $fsh")
            assertTrue("* ts 0..1 dateTime " in fsh, "$dialect: $fsh")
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
            logMessages(Level.WARNING) {
                for (dialect in listOf("ORACLE", "oracle", "unknown")) {
                    assertEquals(0, newCommand(input, dialect = dialect).call())
                }
            }
        assertEquals(listOf("Unknown dialect 'unknown', falling back to DEFAULT"), warnings)
    }

    @Test
    fun `a rejected statement reports its table and still writes both neighbours with comments`(
        @TempDir tempDir: File,
    ) {
        val sql =
            """
            CREATE TABLE A (id INT);
            -- comment with ; delimiter
            CREATE TABLE "S".BROKEN (id ???);
            COMMENT ON COLUMN A.id IS 'before; after';
            /* ; */ CREATE TABLE B (id INT);
            COMMENT ON COLUMN B.id IS 'still here';
            """.trimIndent()
        val input = File(tempDir, "schema.sql").apply { writeText(sql) }
        val errors = logMessages(Level.SEVERE) { assertEquals(1, newCommand(input).call()) }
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
        assertTrue("* aufndat 0..1 dateTime \"Column AUFNDAT of table OS_KERN.FALL\"" in fsh)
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
        val warnings = logMessages(Level.WARNING) { assertEquals(0, newCommand(input).call()) }
        assertEquals(2, warnings.size)
        assertTrue("'MISSING'" in warnings[0] && "FK_MISSING" in warnings[0])
        assertTrue("'T'" in warnings[1] && "EARLY" in warnings[1])
        val output = File(tempDir, "StructureDefinition-t.fsh").readText()
        assertTrue("isPrimaryKey = true" in output)
        assertFalse("uniqueKeyName" in output)
        assertTrue(File(tempDir, "StructureDefinition-other-table.fsh").exists())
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
