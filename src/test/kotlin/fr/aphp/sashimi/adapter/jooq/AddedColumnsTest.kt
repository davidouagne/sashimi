package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.application.ParseResult
import fr.aphp.sashimi.domain.sql.SqlTable
import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.logging.Level

/** The columns that ALTER TABLE adds follow the rules of the columns of CREATE TABLE (#175). */
class AddedColumnsTest {
    private val dialects = listOf("DEFAULT", "ORACLE", "POSTGRES", "MYSQL")

    private class Outcome(
        val result: ParseResult,
        val losses: List<String>,
        val info: List<String>,
    ) {
        val table: SqlTable get() = result.tables.single()
    }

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
        return Outcome(result, warnings.map { it.removePrefix("Knowledge Loss at ") }, info)
    }

    /** Checks that `CREATE TABLE T ([columns])` and then [alters] amount to `CREATE TABLE T ([expected])`. */
    private fun equivalent(
        alters: String,
        expected: String,
        columns: String = "A INT",
        dialects: List<String> = this.dialects,
    ): List<DynamicTest> =
        dialects.map { dialect ->
            dynamicTest("$dialect $alters") {
                val outcome = parse("CREATE TABLE T ($columns);\n$alters", dialect)
                assertFalse(outcome.result.hasSkippedStatements)
                assertEquals(parse("CREATE TABLE T ($expected);", dialect).table, outcome.table)
                assertEquals(emptyList<String>(), outcome.losses)
            }
        }

    @TestFactory
    fun `each form of ADD adds its columns`() =
        listOf(
            equivalent("ALTER TABLE T ADD C INT;", "A INT, C INT"),
            equivalent("ALTER TABLE T ADD COLUMN C VARCHAR(5) NOT NULL;", "A INT, C VARCHAR(5) NOT NULL"),
            equivalent("ALTER TABLE T ADD COLUMN IF NOT EXISTS C INT;", "A INT, C INT"),
            equivalent("ALTER TABLE T ADD IF NOT EXISTS C INT;", "A INT, C INT"),
            equivalent("ALTER TABLE T ADD (C INT, D DECIMAL(5,2));", "A INT, C INT, D DECIMAL(5,2)"),
            equivalent("ALTER TABLE T ADD COLUMN (C INT, D INT);", "A INT, C INT, D INT"),
            equivalent("ALTER TABLE T ADD C INT, ADD COLUMN D INT;", "A INT, C INT, D INT"),
            equivalent("ALTER TABLE T ADD C INT; ALTER TABLE T ADD D INT;", "A INT, C INT, D INT"),
            equivalent("ALTER TABLE T ADD (C INT, CONSTRAINT U UNIQUE (C));", "A INT, C INT, CONSTRAINT U UNIQUE (C)"),
            equivalent(
                "ALTER TABLE T ADD (B NUMBER(5), C VARCHAR2(10) NOT NULL);",
                "A INT, B NUMBER(5), C VARCHAR2(10) NOT NULL",
                dialects = listOf("ORACLE"),
            ),
            equivalent("ALTER TABLE T ADD C BIGINT SIGNED;", "A INT, C BIGINT", dialects = listOf("MYSQL")),
        ).flatten()

    @TestFactory
    fun `inline and later constraints find the added column`() =
        listOf(
            equivalent("ALTER TABLE T ADD COLUMN C INT PRIMARY KEY;", "A INT, C INT PRIMARY KEY"),
            equivalent("ALTER TABLE T ADD C INT UNIQUE CHECK (C > 0);", "A INT, C INT UNIQUE CHECK (C > 0)"),
            equivalent("ALTER TABLE T ADD C INT REFERENCES P (ID);", "A INT, C INT REFERENCES P (ID)"),
            equivalent("ALTER TABLE T ADD E INT; ALTER TABLE T ADD UNIQUE (A, E);", "A INT, E INT, UNIQUE (A, E)"),
            equivalent("ALTER TABLE T ADD UNIQUE (E), ADD E INT;", "A INT, E INT, UNIQUE (E)"),
            equivalent("ALTER TABLE T ADD E INT; CREATE UNIQUE INDEX U ON T (E);", "A INT, E INT CONSTRAINT U UNIQUE"),
            equivalent(
                "ALTER TABLE T ADD C INT; ALTER TABLE T ADD FOREIGN KEY (A) REFERENCES T (C);",
                "A INT, C INT, FOREIGN KEY (A) REFERENCES T (C)",
            ),
            // The statement given to jOOQ starts with a column of its own, called x.
            equivalent("ALTER TABLE T ADD X VARCHAR(5) UNIQUE;", "A INT, X VARCHAR(5) UNIQUE"),
            equivalent("ALTER TABLE T ADD C INT;", "X INT, C INT", columns = "X INT"),
        ).flatten()

    @Test
    fun `a comment finds the added column`() {
        val sql = "CREATE TABLE T (A INT);\nALTER TABLE T ADD C INT;\nCOMMENT ON COLUMN T.C IS 'hello';"
        for (dialect in dialects) {
            val outcome = parse(sql, dialect)
            assertEquals(listOf(null, "hello"), outcome.table.columns.map { it.comment }, dialect)
            assertEquals(emptyList<String>(), outcome.losses, dialect)
        }
    }

    @Test
    fun `an added column has the losses of any column`() {
        val outcome = parse("CREATE TABLE T (A INT);\nALTER TABLE T ADD C INT DEFAULT 1 NOT NULL INVISIBLE;")
        assertEquals(listOf("[2:25]: DEFAULT of column T.C is not transcribed"), outcome.losses)
        assertEquals(listOf("Ignored Physical Details: INVISIBLE"), outcome.info)
        assertFalse(
            outcome.table.columns
                .last()
                .nullable,
        )
    }

    @Test
    fun `a position is a Physical Detail`() {
        val sql = "CREATE TABLE T (A INT);\nALTER TABLE T ADD C INT FIRST, ADD D INT NOT NULL AFTER A;"
        val outcome = parse(sql, "MYSQL")
        assertEquals(listOf("A", "C", "D"), outcome.table.columns.map { it.name.uppercase() })
        assertEquals(emptyList<String>(), outcome.losses)
        assertEquals(listOf("Ignored Physical Details: AFTER, FIRST"), outcome.info)
    }

    @Test
    fun `a key before the statement that adds its column is skipped`() {
        val outcome = parse("CREATE TABLE T (A INT);\nALTER TABLE T ADD UNIQUE (E);\nALTER TABLE T ADD E INT;")
        assertEquals(listOf("[2:19]: Table 'T': UNIQUE skipped: unknown column E"), outcome.losses)
        assertEquals(listOf("A", "E"), outcome.table.columns.map { it.name })
        assertTrue(outcome.table.uniqueKeys.isEmpty())
    }

    @Test
    fun `a column that the table already has keeps its first definition`() {
        val create = "CREATE TABLE T (A INT, B INT);"
        val definition = "VARCHAR(5) DEFAULT 'x' PRIMARY KEY UNIQUE CHECK (A <> 'y') REFERENCES P (ID)"
        for (dialect in dialects) {
            val name = if (dialect == "POSTGRES") "t" else "T"
            // jOOQ gives MySQL names their own case, in keys too.
            val added = (if (dialect == "MYSQL") "A " else "a ") + definition
            val outcome = parse("$create\nALTER TABLE T ADD $added, ADD UNIQUE (B);", dialect)
            assertEquals(parse("CREATE TABLE T (A INT, B INT, UNIQUE (B));", dialect).table, outcome.table, dialect)
            val column =
                outcome.table.columns
                    .first()
                    .name
            assertEquals(listOf("[2:19]: Table '$name': column $column skipped: already declared"), outcome.losses)

            val conditional = parse("$create\nALTER TABLE T ADD COLUMN IF NOT EXISTS $added;", dialect)
            assertEquals(parse(create, dialect).table, conditional.table, dialect)
            assertEquals(emptyList<String>(), conditional.losses, dialect)
        }
    }

    @Test
    fun `a column added twice keeps its first definition`() {
        val outcome = parse("CREATE TABLE T (A INT);\nALTER TABLE T ADD (C INT, C DATE, \"c\" DATE);")
        assertEquals(listOf("A", "C", "c"), outcome.table.columns.map { it.name })
        assertEquals(listOf(false, false, true), outcome.table.columns.map { it.sqlType == "DATE" })
        assertEquals(listOf("[2:27]: Table 'T': column C skipped: already declared"), outcome.losses)
    }

    @Test
    fun `a second primary key is skipped without its column`() {
        val outcome = parse("CREATE TABLE T (A INT PRIMARY KEY);\nALTER TABLE T ADD C INT PRIMARY KEY;")
        assertEquals(listOf("A", "C"), outcome.table.columns.map { it.name })
        assertEquals(setOf("A"), outcome.table.primaryKeyColumns)
        assertEquals(
            listOf("[2:25]: Table 'T' already has a primary key, skipping PRIMARY KEY"),
            outcome.losses,
        )
    }

    @Test
    fun `a statement with an unreadable column is skipped as a whole`() {
        val create = "CREATE TABLE T (A INT);"
        lateinit var outcome: Outcome
        val errors =
            logMessages(Level.SEVERE) {
                outcome = parse("$create\nALTER TABLE T ADD (C ???, D INT DEFAULT 1, CONSTRAINT PK PRIMARY KEY (A));")
            }
        assertTrue(outcome.result.hasSkippedStatements)
        assertEquals(parse(create).table, outcome.table)
        assertEquals(1, errors.size)
        assertEquals(emptyList<String>(), outcome.losses)
        assertTrue("for table T skipped" in errors.single() && "[2:22]" in errors.single(), errors.single())
    }

    @Test
    fun `columns added to a table that cannot be found are one loss`() {
        val added = "ADD (C INT DEFAULT 1, D INT)"
        val missing = parse("CREATE TABLE T (A INT);\nALTER TABLE M $added;")
        assertEquals(listOf("[2:1]: ALTER TABLE 'M' skipped: no preceding CREATE TABLE for C, D"), missing.losses)
        assertFalse(missing.result.hasSkippedStatements)
        assertEquals(1, missing.result.tables.size)

        val ambiguous = parse("CREATE TABLE S1.T (A INT);\nCREATE TABLE S2.T (A INT);\nALTER TABLE T $added;")
        assertEquals(listOf("[3:1]: table name 'T' is ambiguous: S1.T, S2.T"), ambiguous.losses)
        assertEquals(listOf(1, 1), ambiguous.result.tables.map { it.columns.size })
    }

    @TestFactory
    fun `a column may be called like a storage option`() =
        listOf("PARTITION", "OVERFLOW").flatMap {
            equivalent("ALTER TABLE T ADD $it INT;", "A INT, $it INT", dialects = dialects - "MYSQL")
        }

    @Test
    fun `other additions are still losses`() {
        for (addition in listOf("SCOPE FOR (A) IS Q", "REF (A) WITH ROWID", "SYSTEM VERSIONING", "DEFAULT 0 FOR A")) {
            for (dialect in dialects) {
                val outcome = parse("CREATE TABLE T (A INT);\nALTER TABLE T ADD $addition;", dialect)
                assertFalse(outcome.result.hasSkippedStatements, addition)
                assertEquals(1, outcome.table.columns.size, addition)
                assertEquals(1, outcome.losses.size, "$addition: ${outcome.losses}")
            }
        }
    }

    @Test
    fun `text that only looks like a column does not stop the run`() {
        val outcome = parse("CREATE TABLE T (A INT);\nALTER TABLE T ADD COLUMN INDEX (A);")
        assertEquals(listOf("A"), outcome.table.columns.map { it.name })
    }
}
