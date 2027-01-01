package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.mapping.StructureDefinitionMapper
import fr.aphp.sashimi.logMessages
import org.hl7.fhir.r4.model.ElementDefinition.ConstraintSeverity
import org.hl7.fhir.r4.model.StructureDefinition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.logging.Level

/** How MySQL's number types are read, and what is reported as lost (ADR-0008). */
class MySqlTypesTest {
    private val parser = SqlTableParser()

    /** Maps a table that declares `A` with [declaration], followed by a column that must survive it. */
    private fun map(
        declaration: String,
        dialect: String = "MYSQL",
    ): Pair<StructureDefinition, List<String>> {
        lateinit var model: StructureDefinition
        val warnings =
            logMessages(Level.WARNING) {
                val result = parser.parseWithDiagnostics("CREATE TABLE T (A $declaration, B INT);", dialect)
                assertFalse(result.hasSkippedStatements, declaration)
                assertEquals(
                    listOf("A", "B"),
                    result.tables
                        .single()
                        .columns
                        .map { it.name.uppercase() },
                )
                model = StructureDefinitionMapper().map(result.tables).successes.single()
            }
        return model to warnings
    }

    private fun StructureDefinition.typeOfA(): String {
        val elements = differential.element.associateBy { it.path.substringAfter('.') }
        return (elements["a.value"] ?: elements.getValue("a")).typeFirstRep.code
    }

    private fun precisionOf(
        type: String,
        dialect: String = "MYSQL",
    ): Int {
        val columns = parser.parse("CREATE TABLE T (A $type);", dialect).single().columns
        return columns.single().precision
    }

    private fun case(
        type: String,
        fhirType: String,
        vararg losses: String,
    ): DynamicTest =
        dynamicTest(type) {
            val (model, warnings) = map(type)
            assertEquals(fhirType, model.typeOfA())
            assertEquals(losses.map { "Knowledge Loss at $it not transcribed" }, warnings)
        }

    private fun unsigned(
        type: String,
        fhirType: String,
        column: Int,
    ) = case(type, fhirType, "[1:$column]: UNSIGNED of column T.A is")

    @TestFactory
    fun `an unsigned type is a number and its lost sign is reported`() =
        listOf(
            unsigned("TINYINT UNSIGNED", "integer", 27),
            unsigned("TINYINT(3) UNSIGNED", "integer", 30),
            unsigned("SMALLINT UNSIGNED", "integer", 28),
            unsigned("SMALLINT(5) UNSIGNED ZEROFILL", "integer", 31),
            unsigned("INT2 UNSIGNED", "integer", 24),
            unsigned("MEDIUMINT UNSIGNED", "integer", 29),
            unsigned("MEDIUMINT(8) UNSIGNED", "integer", 32),
            unsigned("INT UNSIGNED", "decimal", 23),
            unsigned("INT(10) UNSIGNED ZEROFILL", "decimal", 27),
            unsigned("INTEGER(10) UNSIGNED", "decimal", 31),
            unsigned("INT4 UNSIGNED", "decimal", 24),
            unsigned("BIGINT UNSIGNED", "decimal", 26),
            unsigned("BIGINT(20) UNSIGNED ZEROFILL", "decimal", 30),
            unsigned("INT8 UNSIGNED", "decimal", 24),
            unsigned("INT8(20) UNSIGNED", "decimal", 28),
            unsigned("DECIMAL(5,2) UNSIGNED", "decimal", 32),
            unsigned("DECIMAL(5,2) UNSIGNED ZEROFILL", "decimal", 32),
            unsigned("NUMERIC(5,2) UNSIGNED", "decimal", 32),
            unsigned("FLOAT UNSIGNED", "decimal", 25),
            unsigned("DOUBLE UNSIGNED", "decimal", 26),
            unsigned("DOUBLE PRECISION UNSIGNED", "decimal", 36),
            unsigned("REAL UNSIGNED", "decimal", 24),
        )

    @TestFactory
    fun `what a Logical Model cannot say is reported`() =
        listOf(
            case(
                "FLOAT(7,4) UNSIGNED",
                "decimal",
                "[1:24]: precision of column T.A is",
                "[1:30]: UNSIGNED of column T.A is",
            ),
            case("ENUM('x','y')", "string", "[1:19]: allowed values of column T.A are"),
            case("SET('x','y')", "string", "[1:19]: allowed values of column T.A are"),
            case("GEOMETRY", "string", "[1:19]: type GEOMETRY of column T.A is"),
        )

    @TestFactory
    fun `ZEROFILL alone makes a type unsigned`() =
        listOf(
            unsigned("INT ZEROFILL", "decimal", 23),
            unsigned("INT(5) ZEROFILL UNSIGNED", "decimal", 26),
            unsigned("MEDIUMINT ZEROFILL", "integer", 29),
            unsigned("DECIMAL(5,2) ZEROFILL", "decimal", 32),
        )

    @Test
    fun `ZEROFILL itself stays a Physical Detail`() {
        val details = logMessages(Level.INFO) { parser.parse("CREATE TABLE T (A INT UNSIGNED ZEROFILL);", "MYSQL") }
        assertEquals(listOf("Ignored Physical Details: ZEROFILL"), details)
    }

    @TestFactory
    fun `SIGNED and a display width say nothing and are not reported`() =
        listOf(
            case("TINYINT SIGNED", "integer"),
            case("INT SIGNED", "integer"),
            case("INT(11) SIGNED", "integer"),
            case("BIGINT SIGNED", "decimal"),
            case("DECIMAL(5,2) SIGNED", "decimal"),
            case("INT8(20)", "decimal"),
            case("INT8", "decimal"),
        )

    @TestFactory
    fun `an integer has the precision of its largest value`() =
        listOf(
            "BIGINT UNSIGNED" to 20,
            "BIGINT(20) UNSIGNED ZEROFILL" to 20,
            "BIGINT ZEROFILL" to 20,
            "BIGINT /* big */ UNSIGNED" to 20,
            "INT8 UNSIGNED" to 20,
            "INT8 ZEROFILL" to 20,
            "INT8(20) UNSIGNED" to 20,
            "SERIAL" to 20,
            "BIGINT" to 19,
            "BIGINT SIGNED" to 19,
            "INT8(20)" to 19,
            "INT UNSIGNED" to 10,
            "SMALLINT UNSIGNED" to 5,
            "TINYINT UNSIGNED" to 3,
        ).map { (type, precision) -> dynamicTest(type) { assertEquals(precision, precisionOf(type)) } }

    @Test
    fun `a 64-bit unsigned integer has the same precision in the other dialects`() {
        for (dialect in listOf("DEFAULT", "POSTGRES", "MARIADB")) {
            assertEquals(20, precisionOf("BIGINT UNSIGNED", dialect), dialect)
            assertEquals(19, precisionOf("BIGINT", dialect), dialect)
            assertEquals(10, precisionOf("SERIAL", dialect), dialect)
        }
    }

    @Test
    fun `an unsigned type keeps its precision, scale and constraints`() {
        val sql = "CREATE TABLE T (A DECIMAL(5,2) UNSIGNED DEFAULT 1 NOT NULL PRIMARY KEY, B INT UNSIGNED NOT NULL);"
        val table = parser.parse(sql, "MYSQL").single()
        assertEquals(listOf(5, 2), table.columns.first().let { listOf(it.precision, it.scale) })
        assertEquals(listOf(false, false), table.columns.map { it.nullable })
        assertEquals(setOf("A"), table.primaryKeyColumns)
    }

    @Test
    fun `SERIAL is a mandatory BIGINT UNSIGNED in MySQL only`() {
        val (model, warnings) = map("SERIAL")
        assertEquals("decimal", model.typeOfA())
        assertEquals(
            1,
            model.differential.element
                .first { it.path == "T.a" }
                .min,
        )
        val loss = "Knowledge Loss at [1:19]: IDENTITY and UNSIGNED of column T.A are not transcribed"
        assertEquals(listOf(loss), warnings)

        val (postgres, none) = map("SERIAL", "POSTGRES")
        assertEquals("integer", postgres.typeOfA())
        assertEquals(emptyList<String>(), none)
    }

    @TestFactory
    fun `SERIAL is a Unique Key unless another key already says so`() =
        listOf(
            "A SERIAL, B INT" to listOf(listOf("A")),
            "A SERIAL, B INT, UNIQUE (A, B)" to listOf(listOf("A", "B"), listOf("A")),
            "A SERIAL, CONSTRAINT U UNIQUE (A)" to listOf(listOf("A")),
            "A SERIAL PRIMARY KEY" to emptyList(),
            "A SERIAL, PRIMARY KEY (A)" to emptyList(),
            "A SERIAL, B INT, PRIMARY KEY (A, B)" to listOf(listOf("A")),
        ).map { (columns, keys) ->
            dynamicTest(columns) {
                val table = parser.parse("CREATE TABLE T ($columns);", "MYSQL").single()
                assertEquals(keys, table.uniqueKeys.map { it.columns })
            }
        }

    @TestFactory
    fun `a CHECK on an unsigned column is translated`() =
        listOf("TINYINT UNSIGNED", "INT UNSIGNED", "BIGINT UNSIGNED", "DECIMAL(5,2) UNSIGNED").map { type ->
            dynamicTest(type) {
                val check =
                    map("$type CHECK (A > 0)")
                        .first.differential.elementFirstRep.constraintFirstRep
                assertEquals("(a.value > 0).empty() or (a.value > 0)", check.expression)
                assertEquals(ConstraintSeverity.ERROR, check.severity)
            }
        }
}
