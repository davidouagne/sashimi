package fr.aphp.sashimi

import fr.aphp.sashimi.adapter.jooq.SqlTableParser
import fr.aphp.sashimi.domain.mapping.StructureDefinitionMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** Which columns of a DDL are mandatory elements of the Logical Model. */
class MandatoryColumnsTest {
    /** The minimum cardinality of the elements that hold a column or its value, without the table's name. */
    private fun cardinalities(
        sql: String,
        dialect: String = "DEFAULT",
    ): Map<String, Int> {
        val tables = SqlTableParser().parse(sql, dialect)
        val model = StructureDefinitionMapper().map(tables).successes.single()
        return model.differential.element
            .drop(1)
            .associate { it.path.substringAfter('.').lowercase() to it.min }
            .filterKeys { '.' !in it || it.endsWith(".value") }
    }

    @TestFactory
    fun `primary key columns are mandatory`() =
        listOf(
            "CREATE TABLE t (a INT PRIMARY KEY, b INT);" to mapOf("a" to 1, "b" to 0),
            "CREATE TABLE t (a INT, b INT, PRIMARY KEY (a));" to mapOf("a" to 1, "b" to 0),
            "CREATE TABLE t (a INT, b INT, CONSTRAINT pk PRIMARY KEY (a, b));" to mapOf("a" to 1, "b" to 1),
            "CREATE TABLE t (a INT, b INT); ALTER TABLE t ADD CONSTRAINT pk PRIMARY KEY (a);" to
                mapOf("a" to 1, "b" to 0),
        ).flatMap { case -> listOf("DEFAULT", "ORACLE", "POSTGRES", "MYSQL").map { case to it } }
            .map { (case, dialect) ->
                val (sql, columns) = case
                dynamicTest("$dialect $sql") {
                    val expected = columns + columns.mapKeys { "${it.key}.value" }
                    assertEquals(expected, cardinalities(sql, dialect))
                }
            }

    @Test
    fun `unique columns stay optional`() {
        val sql = "CREATE TABLE t (a DATE UNIQUE, b DATE); CREATE UNIQUE INDEX ix ON t (b);"
        assertEquals(mapOf("a" to 0, "a.value" to 0, "b" to 0, "b.value" to 0), cardinalities(sql))
    }

    @Test
    fun `a skipped primary key makes no column mandatory`() {
        val table = "CREATE TABLE t (a DATE PRIMARY KEY, b DATE);"
        val expected = mapOf("a" to 1, "a.value" to 1, "b" to 0)
        assertEquals(expected, cardinalities("$table ALTER TABLE t ADD CONSTRAINT p2 PRIMARY KEY (b);"))
        assertEquals(
            mapOf("a" to 0, "b" to 0),
            cardinalities("CREATE TABLE t (a DATE, b DATE); ALTER TABLE t ADD PRIMARY KEY (a, nope);"),
        )
    }
}
