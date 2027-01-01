package fr.aphp.sashimi.domain.mapping

import fr.aphp.sashimi.adapter.jooq.SqlTableParser
import org.hl7.fhir.r4.model.IntegerType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory

/**
 * What each SQL type gives, from the documentation of its database and not from jOOQ, whose defaults differ:
 * the FHIR type, then `p` for the precision, `s` for the scale and `len` for the maximum length in characters.
 * A limit must accept every value of the column. The expected facts are in the `types` resources: add a line there
 * before supporting a type.
 */
class SqlTypeCatalogTest {
    @TestFactory
    fun `each type has the limits of its database`(): List<DynamicTest> =
        listOf("MYSQL", "POSTGRES", "ORACLE", "DEFAULT").flatMap { dialect ->
            val catalog = javaClass.getResource("/types/${dialect.lowercase()}.txt")!!.readText()
            catalog.lines().filter { " -> " in it }.map { line ->
                val (type, expected) = line.split(" -> ")
                dynamicTest("$dialect ${type.trim()}") { assertEquals(expected, describe(type.trim(), dialect)) }
            }
        }

    private fun describe(
        type: String,
        dialect: String,
    ): String {
        val result = SqlTableParser().parseWithDiagnostics("CREATE TABLE T (C $type, Z INT);", dialect)
        assertFalse(result.hasSkippedStatements, "the table is lost")
        val model = StructureDefinitionMapper().map(result.tables).successes.single()
        val elements = model.differential.element.associateBy { it.path.substringAfter('.') }
        val value = elements["c.value"] ?: elements.getValue("c")

        fun fixed(fact: String) = (elements["c.$fact"]?.fixed as IntegerType?)?.value
        return listOfNotNull(
            value.typeFirstRep.code,
            fixed("precision")?.let { "p$it" },
            fixed("scale")?.let { "s$it" },
            value.maxLengthElement.value?.let { "len$it" },
        ).joinToString(" ")
    }
}
