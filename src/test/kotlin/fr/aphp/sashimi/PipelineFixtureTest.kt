package fr.aphp.sashimi

import fr.aphp.sashimi.adapter.fsh.FshWriter
import fr.aphp.sashimi.adapter.jooq.SqlTableParser
import fr.aphp.sashimi.domain.mapping.StructureDefinitionMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.io.File

/**
 * Runs the full pipeline (parse → map → write) on each fixture under
 * `src/test/resources/fixtures/<case>/` and compares the produced FSH to
 * the `expected.fsh` file by strict text equality. An optional `cleaned.sql` must
 * parse without skips to identical tables. In these cases each additional table
 * also has a reference file named `expected-<id>.fsh`. An optional `dialect.txt`
 * names the SQL dialect of both files, `DEFAULT` otherwise.
 *
 * To regenerate an `expected.fsh` after an intentional output change:
 * `./gradlew run` (or the built jar) on `input.sql`, review the diff,
 * commit it intentionally. No automatic regeneration.
 */
class PipelineFixtureTest {
    private val parser = SqlTableParser()
    private val mapper = StructureDefinitionMapper()
    private val writer = FshWriter()

    private val fixturesDir = File("src/test/resources/fixtures")

    private fun transcribe(sql: String): String {
        val parsed = parser.parseWithDiagnostics(sql)
        assertFalse(parsed.hasSkippedStatements)
        val result = mapper.map(parsed.tables)
        return writer.write(result.successes.single())
    }

    @Test
    fun `ALTER constraints on FALL_FACHRICHTUNG match inline FSH without ORGAEBENE`() {
        val table = "OS_KERN.FALL_FACHRICHTUNG"
        val columns =
            "FALL_FACHRICHTID NUMBER(38,0) NOT NULL, OEBENEID NUMBER(38,0) NOT NULL, BEGINN DATE, ENDE DATE"
        val constraints =
            listOf(
                "CONSTRAINT PK_FALL_FACHRICHTUNG PRIMARY KEY (FALL_FACHRICHTID)",
                "CONSTRAINT FK1_FALL_FACHRICHTUNG FOREIGN KEY (OEBENEID) REFERENCES OS_KERN.ORGAEBENE (OEBENEID)",
                "CONSTRAINT CH1_FALL_FACHRICHTUNG CHECK (beginn <= ende)",
                "CONSTRAINT UQ_FF UNIQUE (OEBENEID, BEGINN)",
            )
        val inline = "CREATE TABLE $table ($columns, ${constraints.joinToString()});"
        val alters = constraints.joinToString("\n") { "ALTER TABLE $table ADD $it;" }
        assertEquals(transcribe(inline), transcribe("CREATE TABLE $table ($columns);\n$alters"))
    }

    @Test
    fun `unnamed ALTER keys use the same FSH fallback names as inline keys`() {
        val base = "CREATE TABLE t (id INT, code VARCHAR(20)"
        val inline = "$base, PRIMARY KEY (id), UNIQUE (code));"
        val altered = "$base); ALTER TABLE t ADD PRIMARY KEY (id); ALTER TABLE t ADD UNIQUE (code);"
        assertEquals(transcribe(inline), transcribe(altered))
    }

    @TestFactory
    fun `pipeline produces the expected FSH for each fixture`(): List<DynamicTest> {
        val caseDirs = fixturesDir.listFiles { f -> f.isDirectory }
        check(!caseDirs.isNullOrEmpty()) {
            "No fixture found under ${fixturesDir.absolutePath} (cwd=${File(".").absolutePath}): " +
                "the folder is missing or empty, not just without results."
        }
        return caseDirs
            .sortedBy { it.name }
            .map { caseDir -> dynamicTest(caseDir.name) { assertFixture(caseDir) } }
    }

    private fun assertFixture(caseDir: File) {
        val input = File(caseDir, "input.sql").readText()
        val expected = File(caseDir, "expected.fsh").readText()
        val dialectFile = File(caseDir, "dialect.txt")
        val dialect = if (dialectFile.exists()) dialectFile.readText().trim() else "DEFAULT"

        val (tables, skipped) = parser.parseWithDiagnostics(input, dialect)
        assertFalse(skipped, "No statement should be skipped in $caseDir/input.sql")
        val cleaned = File(caseDir, "cleaned.sql")
        if (cleaned.exists()) {
            val reference = parser.parseWithDiagnostics(cleaned.readText(), dialect)
            assertFalse(reference.hasSkippedStatements, "No statement should be skipped in $cleaned")
            assertEquals(reference.tables, tables, "All tables must match the hand-cleaned export")
        }
        val result = mapper.map(tables)
        for (model in result.successes + mapper.mapMissingTargets(tables)) {
            // SUSHI builds the root from the model's Title and Description.
            for (element in model.differential.element.drop(1)) {
                assertFalse(element.short.isNullOrBlank(), "Missing short for ${element.path}")
                assertFalse(element.definition.isNullOrBlank(), "Missing definition for ${element.path}")
            }
        }
        if (cleaned.exists()) {
            assertEquals(tables.size, result.successes.size, "Every exported table must map successfully")
            for (extra in result.successes.filter { it.id != caseDir.name }) {
                val file = File(caseDir, "expected-${extra.id}.fsh")
                assertEquals(file.readText(), writer.write(extra), file.path)
            }
        }
        val sd = result.successes.find { it.id == caseDir.name }
        assertNotNull(sd, "No StructureDefinition with id '${caseDir.name}' produced from $caseDir/input.sql")

        val actual = writer.write(sd!!)
        assertEquals(expected, actual, "Fixture '${caseDir.name}': the generated FSH diverges from expected.fsh")
    }
}
