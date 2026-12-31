package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.mapping.StructureDefinitionMapper
import fr.aphp.sashimi.domain.sql.SqlColumn
import fr.aphp.sashimi.logMessages
import org.hl7.fhir.r4.model.IntegerType
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.logging.Level

/** How the Oracle types are read, and which of their semantics are reported as lost (ADR-0008). */
class OracleTypesTest {
    private val parser = SqlTableParser()

    /** Reads `A` declared with [type], followed by a column that must survive it. */
    private fun read(
        type: String,
        dialect: String = "ORACLE",
    ): Pair<SqlColumn, List<String>> {
        lateinit var column: SqlColumn
        val warnings =
            logMessages(Level.WARNING) {
                val result = parser.parseWithDiagnostics("CREATE TABLE T (A $type NOT NULL, B INT);", dialect)
                assertFalse(result.hasSkippedStatements, type)
                val columns = result.tables.single().columns
                assertEquals(listOf("A", "B"), columns.map { it.name.uppercase() }, type)
                column = columns.first()
            }
        assertFalse(column.nullable, type)
        return column to warnings
    }

    private fun case(
        type: String,
        expected: List<Any>,
        vararg losses: String,
    ): DynamicTest =
        dynamicTest(type) {
            val (column, warnings) = read(type)
            assertEquals(expected, listOf(column.sqlType, column.length, column.precision, column.scale))
            assertEquals(losses.map { "Knowledge Loss at $it not transcribed" }, warnings)
        }

    @TestFactory
    fun `standard semantics are read without a loss`() =
        listOf(
            case("VARCHAR2(10)", listOf("VARCHAR", 10, 0, 0)),
            case("NVARCHAR2(10)", listOf("NVARCHAR", 10, 0, 0)),
            case("CHAR(3)", listOf("CHAR", 3, 0, 0)),
            case("NUMBER", listOf("NUMERIC", 0, 0, 0)),
            case("NUMBER(10,2)", listOf("NUMERIC", 0, 10, 2)),
            case("NUMBER(*,0)", listOf("NUMERIC", 0, 38, 0)),
            case("CLOB", listOf("CLOB", 0, 0, 0)),
            case("NCLOB", listOf("NCLOB", 0, 0, 0)),
            case("RAW(16)", listOf("VARBINARY", 16, 0, 0)),
            case("LONG RAW", listOf("BLOB", 0, 0, 0)),
            case("BIGINT", listOf("BIGINT", 0, 19, 0)),
            case("DATE", listOf("DATE", 0, 0, 0)),
            case("TIMESTAMP(6)", listOf("TIMESTAMP", 0, 6, 0)),
            case("TIMESTAMP(6) WITH TIME ZONE", listOf("TIMESTAMP WITH TIME ZONE", 0, 6, 0)),
            case("NUMBER(5,-2)", listOf("NUMERIC", 0, 5, -2)),
            case("FLOAT", listOf("FLOAT", 0, 0, 0)),
            case("INTERVAL YEAR TO MONTH", listOf("INTERVAL YEAR TO MONTH", 0, 0, 0)),
        )

    @TestFactory
    fun `lost semantics are reported and the type is kept`() =
        listOf(
            case("VARCHAR2(10 BYTE)", listOf("VARCHAR", 10, 0, 0), "[1:31]: BYTE length semantics of column T.A are"),
            case("VARCHAR2(10 char)", listOf("VARCHAR", 10, 0, 0), "[1:31]: CHAR length semantics of column T.A are"),
            case("CHAR(1 CHAR)", listOf("CHAR", 1, 0, 0), "[1:26]: CHAR length semantics of column T.A are"),
            case(
                "TIMESTAMP(3) WITH LOCAL TIME ZONE",
                listOf("TIMESTAMP WITH TIME ZONE", 0, 3, 0),
                "[1:37]: LOCAL time zone of column T.A is",
            ),
            case(
                "TIMESTAMP WITH LOCAL TIME ZONE",
                listOf("TIMESTAMP WITH TIME ZONE", 0, 0, 0),
                "[1:34]: LOCAL time zone of column T.A is",
            ),
        )

    @TestFactory
    fun `a precision that jOOQ drops is reported once`() =
        listOf(
            case("FLOAT(126)", listOf("FLOAT", 0, 0, 0), "[1:24]: precision of column T.A is"),
            case(
                "INTERVAL DAY(2) TO SECOND(6)",
                listOf("INTERVAL DAY TO SECOND", 0, 0, 0),
                "[1:31]: precision of column T.A is",
            ),
        )

    @Test
    fun `a negative scale reaches the model`() {
        val tables = parser.parse("CREATE TABLE T (A NUMBER(5,-2));", "ORACLE")
        val elements =
            StructureDefinitionMapper()
                .map(tables)
                .successes
                .single()
                .differential.element
        val scale = elements.single { it.path.endsWith(".scale") }.fixed as IntegerType
        assertEquals(-2, scale.value)
    }

    @TestFactory
    fun `an unknown type becomes text and is named`() =
        listOf(
            "XMLTYPE",
            "SYS.XMLTYPE",
            "\"MDSYS\".\"SDO_GEOMETRY\"",
            "\"HR\".\"NUMBER\"",
            "LONG",
            "BFILE",
            "ROWID",
            "UUID",
        ).map { case(it, listOf("CLOB", 0, 0, 0), "[1:19]: type $it of column T.A is") } +
            listOf(
                case("UROWID(4000)", listOf("CLOB", 0, 0, 0), "[1:19]: type UROWID of column T.A is"),
                case("VECTOR(3, FLOAT32)", listOf("CLOB", 0, 0, 0), "[1:19]: type VECTOR of column T.A is"),
                case("V(1,2)", listOf("CLOB", 0, 0, 0), "[1:19]: type V of column T.A is"),
                // Too short to rewrite in place. No such name has a FHIR type of its own.
                case("T1", listOf("T1", 0, 0, 0), "[1:19]: type T1 of column T.A is"),
            )

    @Test
    fun `other dialects keep their own reading of the same words`() {
        for (dialect in listOf("DEFAULT", "POSTGRES", "MYSQL")) {
            val (raw, warnings) = read("RAW(16)", dialect)
            assertEquals("RAW", raw.sqlType, dialect)
            assertEquals(emptyList<String>(), warnings, dialect)
            assertEquals(emptyList<String>(), read("UUID", dialect).second, dialect)
        }
    }

    @Test
    fun `text that is not a type still skips the table`() {
        val errors =
            logMessages(Level.SEVERE) {
                assertTrue(parser.parseWithDiagnostics("CREATE TABLE T (A ???);", "ORACLE").hasSkippedStatements)
            }
        assertEquals(1, errors.size)
    }
}
