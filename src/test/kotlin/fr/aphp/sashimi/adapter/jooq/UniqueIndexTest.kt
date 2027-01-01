package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.domain.mapping.StructureDefinitionMapper
import fr.aphp.sashimi.domain.sql.SqlTable
import fr.aphp.sashimi.domain.sql.SqlUniqueKey
import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.logging.Level

/** What a CREATE UNIQUE INDEX and a COMMENT ON CONSTRAINT add to their table. */
class UniqueIndexTest {
    private val parser = SqlTableParser()
    private val create = "CREATE TABLE S.T (A INT, B INT, \"c d\" INT"

    /** Returns the tables and the messages: Knowledge Losses, then Physical Details. */
    private fun parse(
        sql: String,
        dialect: String = "DEFAULT",
    ): Pair<List<SqlTable>, List<String>> {
        lateinit var tables: List<SqlTable>
        lateinit var details: List<String>
        val losses =
            logMessages(Level.WARNING) {
                details =
                    logMessages(Level.INFO) {
                        val result = parser.parseWithDiagnostics(sql, dialect)
                        assertFalse(result.hasSkippedStatements, sql)
                        tables = result.tables
                    }
            }
        return tables to losses + details
    }

    @TestFactory
    fun `an index on columns is the Unique Key of the same name`() =
        listOf(
            "IX ON S.T (A, B)",
            "S.IX ON T (A ASC, B DESC NULLS LAST)",
            "IF NOT EXISTS IX ON S.T (A, B)",
            "CONCURRENTLY IX ON ONLY S.T (A, B text_pattern_ops)",
        ).flatMap { index -> listOf("DEFAULT", "ORACLE", "POSTGRES", "MYSQL").map { index to it } }
            .map { (index, dialect) ->
                dynamicTest("$dialect $index") {
                    val (tables, warnings) = parse("$create); CREATE UNIQUE INDEX $index;", dialect)
                    assertEquals(parser.parse("$create, CONSTRAINT IX UNIQUE (A, B));", dialect), tables)
                    assertEquals(emptyList<String>(), warnings)
                }
            }

    @Test
    fun `an index keeps the case of quoted names`() {
        val table = parse("$create); CREATE UNIQUE INDEX \"Ix\" ON S.T (\"c d\");").first.single()
        assertEquals(listOf(SqlUniqueKey("Ix", listOf("c d"))), table.uniqueKeys)
    }

    @Test
    fun `storage clauses of an index are Physical Details`() {
        val (tables, warnings) =
            parse("$create); CREATE UNIQUE INDEX IX ON S.T USING btree (A) INCLUDE (B) PCTFREE 10 TABLESPACE X;")
        assertEquals(
            listOf("A"),
            tables
                .single()
                .uniqueKeys
                .single()
                .columns,
        )
        assertEquals(listOf("Ignored Physical Details: INCLUDE, USING BTREE"), warnings)
    }

    @TestFactory
    fun `an index on anything but whole columns documents the uniqueness`() =
        listOf(
            "(UPPER(A))" to "UNIQUE (UPPER(A))",
            "(A, lower((B)::text))" to "UNIQUE (A, lower((B)::text))",
            "(A,\n  0)" to "UNIQUE (A, 0)",
            "(A, NULL)" to "UNIQUE (A, NULL)",
            "(A + B)" to "UNIQUE (A + B)",
            "(A(10))" to "UNIQUE (A(10))",
            "(CASE WHEN A IS NULL THEN B END)" to "UNIQUE (CASE WHEN A IS NULL THEN B END)",
            "(PKG.F(A, 'x)'))" to "UNIQUE (PKG.F(A, 'x)'))",
            "(A) WHERE (B  IS NULL)" to "UNIQUE (A) WHERE (B IS NULL)",
        ).map { (keys, text) ->
            dynamicTest(keys) {
                for (dialect in listOf("DEFAULT", "ORACLE", "POSTGRES", "MYSQL")) {
                    val (tables, warnings) = parse("$create); CREATE UNIQUE INDEX \"IX\" ON S.T $keys;", dialect)
                    val table = tables.single()
                    val expression = table.uniqueExpressions.single()
                    assertEquals("IX" to text, expression.name to expression.sourceText, dialect)
                    val rest = table.copy(uniqueExpressions = emptyList())
                    assertEquals(parser.parse("$create);", dialect).single(), rest, dialect)
                    assertEquals(emptyList<String>(), warnings, dialect)
                }
            }
        }

    @Test
    fun `an index that only backs a declared key adds nothing, wherever it stands`() {
        val index = "CREATE UNIQUE INDEX IX ON S.T (B, A);"
        for (key in listOf("PRIMARY KEY (A, B)", "UNIQUE (A, B)")) {
            val added = "ALTER TABLE S.T ADD CONSTRAINT K $key;"
            val expected = parser.parse("$create); $added")
            for (sql in listOf("$create); $index $added", "$create); $added $index", "$index $create); $added")) {
                assertEquals(expected to emptyList<String>(), parse(sql), sql)
            }
        }
    }

    @Test
    fun `an index that contains the primary key adds nothing, wherever it stands`() {
        val index = "CREATE UNIQUE INDEX IX ON S.T (B, A);"
        val key = "ALTER TABLE S.T ADD CONSTRAINT K PRIMARY KEY (A);"
        val expected = parser.parse("$create); $key")
        for (sql in listOf("$create); $index $key", "$create); $key $index", "$index $create); $key")) {
            assertEquals(expected to emptyList<String>(), parse(sql), sql)
        }
    }

    /** The columns of the Unique Keys of table T, by name. */
    private fun keysOf(
        sql: String,
        dialect: String = "DEFAULT",
    ): Map<String?, List<String>> {
        val (tables, warnings) = parse(sql, dialect)
        assertEquals(emptyList<String>(), warnings, sql)
        return tables.single().uniqueKeys.associate { it.name to it.columns }
    }

    @Test
    fun `an index that contains a key of mandatory columns adds nothing`() {
        val index = "CREATE UNIQUE INDEX IX ON T (B, A);"
        for (mandatory in listOf("A INT NOT NULL", "A INT CHECK (A IS NOT NULL)")) {
            assertEquals(
                mapOf("U" to listOf("A")),
                keysOf("CREATE TABLE T ($mandatory, B INT, CONSTRAINT U UNIQUE (A)); $index"),
                mandatory,
            )
        }
        val keys = "A INT, B INT, C INT, CONSTRAINT P PRIMARY KEY (A, C), CONSTRAINT U UNIQUE (A)"
        assertEquals(mapOf("U" to listOf("A")), keysOf("CREATE TABLE T ($keys); $index"))
    }

    @Test
    fun `an index that contains a key with a nullable column is a Unique Key`() {
        val table = "CREATE TABLE T (A INT, B INT NOT NULL, C INT, CONSTRAINT U UNIQUE (A, B));"
        assertEquals(
            mapOf("U" to listOf("A", "B"), "IX" to listOf("A", "B", "C")),
            keysOf("$table CREATE UNIQUE INDEX IX ON T (A, B, C);"),
        )
    }

    @Test
    fun `a UNIQUE constraint that contains the primary key is a Unique Key`() {
        val sql = "CREATE TABLE T (A INT PRIMARY KEY, B INT, CONSTRAINT U UNIQUE (A, B));"
        assertEquals(mapOf("U" to listOf("A", "B")), keysOf(sql))
    }

    @Test
    fun `an index makes a wider one redundant in any order`() {
        val table = "CREATE TABLE T (A INT NOT NULL, B INT NOT NULL);"
        val narrow = "CREATE UNIQUE INDEX I1 ON T (A);"
        val wide = "CREATE UNIQUE INDEX I2 ON T (A, B);"
        for (sql in listOf("$table $narrow $wide", "$table $wide $narrow")) {
            assertEquals(mapOf("I1" to listOf("A")), keysOf(sql), sql)
        }
        val same = "CREATE UNIQUE INDEX I3 ON T (B, A);"
        assertEquals(mapOf("I2" to listOf("A", "B")), keysOf("$table $wide $same"))
    }

    @TestFactory
    fun `an index on an expression or on some rows adds nothing when its columns contain a key`() =
        listOf(
            "(A, UPPER(B))" to false,
            "(UPPER(B), \"A\" DESC)" to false,
            "(A, B) WHERE B > 0" to false,
            "(A) WHERE B > 0" to false,
            "(B, N, UPPER(B))" to false,
            "(UPPER(A))" to true,
            "(A(10), N)" to true,
            "(N, UPPER(B))" to true,
            "(N) WHERE B > 0" to true,
        ).map { (keys, isKept) ->
            dynamicTest(keys) {
                val columns = "A INT PRIMARY KEY, B INT NOT NULL, N INT, CONSTRAINT U UNIQUE (N)"
                val narrow = "CREATE UNIQUE INDEX I1 ON T (B);"
                for (dialect in listOf("DEFAULT", "ORACLE")) {
                    val sql = "CREATE TABLE T ($columns); CREATE UNIQUE INDEX IX ON T $keys; $narrow"
                    val (tables, warnings) = parse(sql, dialect)
                    val table = tables.single()
                    assertEquals(if (isKept) listOf("IX") else emptyList(), table.uniqueExpressions.map { it.name })
                    assertEquals(listOf("U", "I1"), table.uniqueKeys.map { it.name })
                    assertEquals(emptyList<String>(), warnings)
                }
            }
        }

    @Test
    fun `columns named like keywords never cost an index on an expression`() {
        val names = listOf("LEVEL", "ROWNUM", "PRIOR", "NOT", "EXISTS", "UNIQUE", "ARRAY", "DATE", "\"level\"")
        for (dialect in listOf("DEFAULT", "ORACLE", "POSTGRES", "MYSQL")) {
            for (name in names) {
                val sql = "$create); CREATE UNIQUE INDEX IX ON S.T ($name, UPPER(B));"
                val (tables, warnings) = parse(sql, dialect)
                assertEquals(1, tables.single().uniqueExpressions.size, "$dialect $name")
                assertEquals(emptyList<String>(), warnings, "$dialect $name")
            }
        }
    }

    @Test
    fun `an index that contains a key and an unknown column is reported`() {
        val (tables, warnings) =
            parse("CREATE TABLE T (A INT PRIMARY KEY);\nCREATE UNIQUE INDEX IX ON T (A, NOPE);")
        assertEquals(emptyList<SqlUniqueKey>(), tables.single().uniqueKeys)
        assertEquals(
            listOf("Knowledge Loss at [2:1]: Table 'T': UNIQUE IX skipped: unknown column NOPE"),
            warnings,
        )
    }

    @Test
    fun `an index on an expression makes no other one redundant`() {
        val table = "CREATE TABLE T (A INT NOT NULL, B INT);"
        for (keys in listOf("(A) WHERE B > 0", "(A, UPPER(B))")) {
            val sql = "$table CREATE UNIQUE INDEX I1 ON T $keys; CREATE UNIQUE INDEX I2 ON T (A, B);"
            val parsed = parse(sql).first.single()
            assertEquals(listOf("I1"), parsed.uniqueExpressions.map { it.name }, sql)
            assertEquals(listOf("I2"), parsed.uniqueKeys.map { it.name }, sql)
        }
    }

    @Test
    fun `an index that is not transcribed makes no other one redundant`() {
        val sql =
            """
            CREATE TABLE T (A INT NOT NULL, B INT NOT NULL, C INT, CONSTRAINT U UNIQUE (C));
            CREATE UNIQUE INDEX U ON T (A);
            CREATE UNIQUE INDEX IX ON T (A, B);
            """.trimIndent()
        val (tables, warnings) = parse(sql)
        assertEquals(listOf("U", "IX"), tables.single().uniqueKeys.map { it.name })
        assertEquals(
            listOf("Knowledge Loss at [2:1]: CREATE UNIQUE INDEX U skipped: 'T' has another UNIQUE of that name"),
            warnings,
        )
    }

    @Test
    fun `a MySQL SERIAL column makes a wider index redundant`() {
        val table = "CREATE TABLE T (A SERIAL, B INT);"

        fun keys(index: String): List<SqlUniqueKey> {
            val sql = "$table CREATE UNIQUE INDEX IX ON T ($index);"
            return parser.parse(sql, "MYSQL").single().uniqueKeys
        }
        assertEquals(listOf(SqlUniqueKey(null, listOf("A"))), keys("B, A"))
        assertEquals(listOf(SqlUniqueKey("IX", listOf("A"))), keys("A"))
    }

    @Test
    fun `an index that cannot be placed is reported`() {
        val sql =
            """
            $create);
            CREATE UNIQUE INDEX I1 ON S.T (A, NOPE);
            CREATE UNIQUE INDEX I2 ON S.MISSING (A);
            CREATE UNIQUE INDEX I3 ON S.MISSING (UPPER(A));
            """.trimIndent()
        val (tables, warnings) = parse(sql)
        assertEquals(parser.parse("$create);"), tables)
        assertEquals(
            listOf(
                "Knowledge Loss at [2:1]: Table 'S.T': UNIQUE I1 skipped: unknown column NOPE",
                "Knowledge Loss at [3:1]: CREATE UNIQUE INDEX I2 skipped: no CREATE TABLE for 'S.MISSING'",
                "Knowledge Loss at [4:1]: CREATE UNIQUE INDEX I3 skipped: no CREATE TABLE for 'S.MISSING'",
            ),
            warnings,
        )
    }

    @Test
    fun `an index named like a constraint never costs the table`() {
        val sql =
            """
            $create, CONSTRAINT CK CHECK (A > 0), CONSTRAINT UQ UNIQUE (A));
            CREATE UNIQUE INDEX CK ON S.T (UPPER(A));
            CREATE UNIQUE INDEX "C-K" ON S.T (UPPER(B));
            CREATE UNIQUE INDEX "C_K" ON S.T (LOWER(B));
            CREATE UNIQUE INDEX ON S.T (B) WHERE A = 1;
            CREATE UNIQUE INDEX ON S.T (B) WHERE A <> 1;
            CREATE UNIQUE INDEX UQ ON S.T (B);
            """.trimIndent()
        val (tables, warnings) = parse(sql)
        assertEquals(
            listOf("Knowledge Loss at [7:1]: CREATE UNIQUE INDEX UQ skipped: 'S.T' has another UNIQUE of that name"),
            warnings,
        )
        val root =
            StructureDefinitionMapper()
                .map(tables)
                .successes
                .single()
                .differential.elementFirstRep
        assertEquals(
            listOf("ck", "ck-2", "c-k", "c-k-2", "unique-b-where-a-1", "unique-b-where-a-1-2"),
            root.constraint.map { it.key },
        )
    }

    @Test
    fun `an index on a skipped table is not reported again`() {
        val warnings =
            logMessages(Level.WARNING) { parser.parse("CREATE TABLE B (A ???); CREATE UNIQUE INDEX I ON B (A);") }
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `comments follow their constraint`() {
        val sql =
            """
            $create,
                CONSTRAINT pk PRIMARY KEY (A), CONSTRAINT uq UNIQUE (B), CONSTRAINT ck CHECK (A > 0),
                CONSTRAINT fk FOREIGN KEY (B) REFERENCES P (ID));
            COMMENT ON CONSTRAINT pk ON S.T IS 'the pk; really';
            COMMENT ON CONSTRAINT uq ON T IS 'the uq';
            COMMENT ON CONSTRAINT ck ON S.T IS 'the ck';
            COMMENT ON CONSTRAINT fk ON S.T IS 'the fk';
            COMMENT ON CONSTRAINT fk ON S.T IS 'again';
            COMMENT ON CONSTRAINT nope ON S.T IS 'lost';
            """.trimIndent()
        for (dialect in listOf("DEFAULT", "POSTGRES", "MYSQL")) {
            val (tables, warnings) = parse(sql, dialect)
            val table = tables.single()
            assertEquals("the pk; really", table.primaryKeyComment, dialect)
            assertEquals("the uq", table.uniqueKeys.single().comment, dialect)
            assertEquals("the ck", table.checks.single().comment, dialect)
            assertEquals("the fk", table.foreignKeys.single().comment, dialect)
            assertEquals(
                listOf(
                    "Knowledge Loss at [8:1]: duplicate COMMENT ON CONSTRAINT fk ON S.T: ignored",
                    "Knowledge Loss at [9:1]: COMMENT ON CONSTRAINT nope ON S.T matches no constraint: ignored",
                ),
                warnings,
                dialect,
            )
        }
    }

    @Test
    fun `comments on schemas, indexes and domain constraints are lost`() {
        val sql =
            "COMMENT ON SCHEMA S IS 'x';\nCOMMENT ON INDEX S.IX IS 'x';\nCOMMENT ON CONSTRAINT C ON DOMAIN D IS 'x';"
        assertEquals(
            listOf(
                "Knowledge Loss at [1:1]: COMMENT ON SCHEMA S is not transcribed",
                "Knowledge Loss at [2:1]: COMMENT ON INDEX S.IX is not transcribed",
                "Knowledge Loss at [3:1]: COMMENT ON CONSTRAINT C is not transcribed",
            ),
            parse(sql).second,
        )
    }

    @Test
    fun `a column in several Unique Keys names the first and reports the others`() {
        val tables = parser.parse("$create, CONSTRAINT U UNIQUE (A, B)); CREATE UNIQUE INDEX IX ON S.T (B);")
        val warnings =
            logMessages(Level.WARNING, StructureDefinitionMapper::class.java) {
                assertEquals(1, StructureDefinitionMapper().map(tables).successes.size)
            }
        assertEquals(
            listOf("Knowledge Loss: Table 'S.T': column B is only linked to Unique Key U, not to IX"),
            warnings,
        )
    }
}
