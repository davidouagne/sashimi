package fr.aphp.sashimi.parser

import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.logging.Level

class SqlKeyTest {
    private val parser = SqlTableParser()

    @Test
    fun `invalid keys are skipped in order without blocking later valid keys`() {
        val sql =
            """
            CREATE TABLE U (A INT, "Code" INT, PRIMARY KEY (Q), UNIQUE (A, "code"));
            ALTER TABLE U ADD CONSTRAINT FK_U FOREIGN KEY (NOPE) REFERENCES M (ID);
            ALTER TABLE U ADD PRIMARY KEY (a);
            ALTER TABLE U ADD UNIQUE ("Code");
            """.trimIndent()
        val warnings =
            logMessages(Level.WARNING) {
                val table = parser.parse(sql).single()
                assertEquals(setOf("A"), table.primaryKeyColumns)
                assertEquals(listOf("Code"), table.uniqueKeys.single().columns)
                assertTrue(table.foreignKeys.isEmpty())
            }
        assertEquals(
            listOf(
                "Table 'U': PRIMARY KEY skipped: unknown column Q",
                "Table 'U': UNIQUE skipped: unknown column code",
                "Table 'U': FK_U skipped: unknown column NOPE",
            ),
            warnings,
        )
    }

    @Test
    fun `composite foreign key with undeclared columns is skipped entirely`() {
        val warnings =
            logMessages(Level.WARNING) {
                val sql = "CREATE TABLE T (A INT, FOREIGN KEY (A, X, Z) REFERENCES M (I, J, K));"
                val table = parser.parse(sql).single()
                assertTrue(table.foreignKeys.isEmpty())
            }
        assertEquals(listOf("Table 'T': FOREIGN KEY skipped: unknown columns X, Z"), warnings)
    }
}
