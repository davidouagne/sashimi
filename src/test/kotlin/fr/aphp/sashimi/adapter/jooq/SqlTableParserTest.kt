package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.logMessages
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.logging.Level

class SqlTableParserTest {
    private val parser = SqlTableParser()

    @Test
    fun `a column check after an index specification remains a constraint`() {
        val prefix = "CREATE TABLE T (A INT PRIMARY KEY"
        val suffix = " CHECK (A > 0));"
        val expected = parser.parse(prefix + suffix).single()
        assertEquals(1, expected.checks.size)
        assertEquals(expected, parser.parse("$prefix USING INDEX IX$suffix").single())
    }

    @Test
    fun `a SELECT expression is not a column list for retry`() {
        val result = parser.parseWithDiagnostics("CREATE TABLE T AS SELECT ABS(1) PCTFREE 10;")
        assertTrue(result.hasSkippedStatements)
        assertTrue(result.tables.isEmpty())
    }

    @TestFactory
    fun `Oracle table attributes preserve columns literals and checks`() =
        listOf(
            "STORAGE (INITIAL 65536 NEXT 1048576 BUFFER_POOL DEFAULT)",
            "PCTFREE 10",
            "PCTUSED 40",
            "INITRANS 1",
            "MAXTRANS 255",
            "SEGMENT CREATION IMMEDIATE",
            "COMPRESS",
            "NOCOMPRESS",
            "COMPRESS FOR OLTP",
            "CACHE",
            "NOCACHE",
            "MONITORING",
            "NOMONITORING",
            "PARALLEL 4",
            "NOPARALLEL",
            "ENABLE ROW MOVEMENT",
            "ROWDEPENDENCIES",
            "ORGANIZATION HEAP",
            "LOB (B) STORE AS BASICFILE (NOCACHE)",
            "LOB (B) STORE AS SECUREFILE (STORAGE(INITIAL 1) TABLESPACE X NOCACHE LOGGING)",
            "PARTITION BY HASH (B) PARTITIONS 4",
        ).map { clause ->
            dynamicTest(clause) {
                val ddl = """CREATE TABLE T ("A)" VARCHAR(50), B BLOB, CHECK ("A)" <> '); USING INDEX' /* ) */))"""
                val expected = parser.parse(ddl).single()
                val result = parser.parseWithDiagnostics("$ddl $clause;")
                assertFalse(result.hasSkippedStatements)
                assertEquals(expected, result.tables.single())
            }
        }

    @Test
    fun `attribute warnings never print a trailing literal`() {
        val sql = "CREATE TABLE T (A INT) 'secret';"
        val warnings = logMessages(Level.WARNING) { assertEquals(1, parser.parse(sql).size) }
        assertEquals(listOf("Ignored Oracle physical clauses: table attributes (unknown)"), warnings)
    }

    @Test
    fun `valid MySQL table options are kept without a warning`() {
        val sql = "CREATE TABLE T (A INT) ENGINE=InnoDB COMMENT='x';"
        val expected = parser.parse("CREATE TABLE T (A INT)", "MYSQL").single()
        val warnings = logMessages(Level.WARNING) { assertEquals(expected, parser.parse(sql, "MYSQL").single()) }
        assertTrue(warnings.isEmpty(), warnings.toString())
    }

    @Test
    fun `the Oracle export from issue 142 equals the same DDL cleaned by hand`() {
        val export =
            """
            CREATE TABLE "S"."T" (
              "A" NUMBER(*,0) NOT NULL ENABLE,
              CONSTRAINT "PK" PRIMARY KEY ("A")
                USING INDEX PCTFREE 10 INITRANS 2 MAXTRANS 255 COMPUTE STATISTICS
                STORAGE(INITIAL 65536 NEXT 1048576) TABLESPACE "X" ENABLE
            ) SEGMENT CREATION IMMEDIATE PCTFREE 10 PCTUSED 40 INITRANS 1 MAXTRANS 255
              NOCOMPRESS LOGGING
              STORAGE(INITIAL 65536 NEXT 1048576 MINEXTENTS 1 MAXEXTENTS 2147483645
                      PCTINCREASE 0 FREELISTS 1 FREELIST GROUPS 1 BUFFER_POOL DEFAULT
                      FLASH_CACHE DEFAULT CELL_FLASH_CACHE DEFAULT)
              TABLESPACE "X";
            """.trimIndent()
        val cleaned = """CREATE TABLE "S"."T" ("A" NUMBER(*,0) NOT NULL, CONSTRAINT "PK" PRIMARY KEY ("A"));"""

        val result = parser.parseWithDiagnostics(export)

        assertFalse(result.hasSkippedStatements)
        assertEquals(parser.parse(cleaned).single(), result.tables.single())
    }

    @Test
    fun `index specifications stop before the next constraint in CREATE and ALTER`() {
        val key = "CONSTRAINT PK PRIMARY KEY (A)"
        val columns = "CREATE TABLE T (A INT, B INT"
        val expected = parser.parse("$columns, $key, UNIQUE (B));").single()
        for (spec in listOf("PK_I", "(CREATE UNIQUE INDEX PK_I ON T (A, B)) ENABLE", "STORAGE(INITIAL 1) ENABLE")) {
            val constraint = "$key USING INDEX $spec"
            assertEquals(expected, parser.parse("$columns, $constraint, UNIQUE (B));").single())
            assertEquals(expected, parser.parse("$columns); ALTER TABLE T ADD $constraint, ADD UNIQUE (B);").single())
        }
    }

    @Test
    fun `CHECK source preserves nested syntax quoted tokens and comments across CREATE and ALTER`() {
        val sql =
            """
            CREATE TABLE t (
                "X)" VARCHAR(40), STATUS CHAR(1), beginn DATE, ende DATE,
                CHECK (  NVL(ende,
                              beginn)   >= beginn  ),
                CHECK (STATUS IN ('J','N')),
                CHECK ("X)" <> 'it''s  )' /* ( */ AND "X)" <> '(')
            );
            ALTER TABLE t ADD CONSTRAINT ck CHECK (
                "X)" <> ')' -- ) ignored
                /* -- kept */ AND STATUS IS NOT NULL
            );
            """.trimIndent()
        val result = parser.parseWithDiagnostics(sql)
        assertFalse(result.hasSkippedStatements)
        val table = result.tables.single()
        assertEquals(
            listOf(
                "NVL(ende, beginn) >= beginn",
                "STATUS IN ('J','N')",
                """"X)" <> 'it''s  )' /* ( */ AND "X)" <> '('""",
                """"X)" <> ')' /* -- kept */ AND STATUS IS NOT NULL""",
            ),
            table.checks.map { it.sourceText },
        )
    }

    @TestFactory
    fun `table and column comments follow resolved identifier case and quoting`() =
        listOf(
            Triple("\"OS_KERN\".\"T\" (\"ENDE\" DATE)", "OS_KERN.T.ENDE", true),
            Triple("OS_KERN.T (ENDE DATE)", "\"OS_KERN\".\"T\".\"ENDE\"", true),
            Triple("\"OS_KERN\".\"T\" (\"ENDE\" DATE)", "\"OS_KERN\".\"T\".\"ENDE\"", true),
            Triple("OS_KERN.T (ENDE DATE)", "OS_KERN.T.ENDE", true),
            Triple("os_kern.t (ende DATE)", "OS_KERN.T.ENDE", true),
            Triple("\"os_kern\".\"t\" (\"ENDE\" DATE)", "OS_KERN.T.ENDE", false),
            Triple("OS_KERN.T (ENDE DATE)", "T.ENDE", true),
        ).map { (declaration, column, matches) ->
            dynamicTest("$declaration with comments on $column") {
                val sql =
                    """
                    CREATE TABLE $declaration;
                    COMMENT ON TABLE ${column.substringBeforeLast('.')} IS 't';
                    COMMENT ON COLUMN $column IS 'c';
                    """.trimIndent()
                val table = parser.parse(sql).single()
                assertEquals(if (matches) "t" else null, table.comment)
                assertEquals(if (matches) "c" else null, table.columns.single().comment)
            }
        }

    @Test
    fun `first matching comment wins without conflating quoted column case`() {
        val sql =
            """
            CREATE TABLE T (ENDE DATE, "ende" DATE);
            COMMENT ON TABLE "T" IS 'first';
            COMMENT ON TABLE T IS 'later';
            COMMENT ON COLUMN "T"."ENDE" IS 'first';
            COMMENT ON COLUMN T.ende IS 'later';
            COMMENT ON COLUMN T.ende IS 'later';
            """.trimIndent()
        val warnings =
            logMessages(Level.WARNING) {
                val table = parser.parse(sql).single()
                assertEquals("first", table.comment)
                assertEquals(listOf("first", null), table.columns.map { it.comment })
            }
        assertEquals(
            listOf(
                "duplicate COMMENT ON TABLE T: ignored",
                "duplicate COMMENT ON COLUMN T.ende: ignored",
                "duplicate COMMENT ON COLUMN T.ende: ignored",
            ),
            warnings,
        )
    }

    @Test
    fun `conditional PostgreSQL additions resolve the table after IF EXISTS and optional ONLY`() {
        val sql =
            """
            CREATE TABLE IF NOT EXISTS public.t (id INT, code INT);
            ALTER TABLE IF EXISTS public.t ADD PRIMARY KEY (id);
            ALTER TABLE IF EXISTS ONLY public.t ADD UNIQUE (code);
            """.trimIndent()
        val result = parser.parseWithDiagnostics(sql, "POSTGRES")
        assertFalse(result.hasSkippedStatements)
        val table = result.tables.single()
        assertEquals(setOf("id"), table.primaryKeyColumns)
        assertEquals(listOf("code"), table.uniqueKeys.single().columns)
    }

    @Test
    fun `ALTER TABLE IF NOT EXISTS is not a conditional addition and is ignored`() {
        val create = "CREATE TABLE t (id INT, code INT);"
        val result = parser.parseWithDiagnostics("$create ALTER TABLE IF NOT EXISTS t ADD UNIQUE (code);", "POSTGRES")
        assertFalse(result.hasSkippedStatements)
        assertEquals(parser.parse(create, "POSTGRES"), result.tables)
    }

    @Test
    fun `MySQL CONSTRAINT without a symbol produces unnamed keys`() {
        val create = "CREATE TABLE t (id INT, parent_id INT"
        val keys = "PRIMARY KEY (id), FOREIGN KEY (parent_id) REFERENCES parent(id)"
        val sql =
            """
            $create);
            ALTER TABLE t ADD CONSTRAINT PRIMARY KEY (id),
                ADD CONSTRAINT FOREIGN KEY (parent_id) REFERENCES parent(id);
            """.trimIndent()
        val result = parser.parseWithDiagnostics(sql, "MYSQL")
        assertFalse(result.hasSkippedStatements)
        assertEquals(parser.parse("$create, $keys);", "MYSQL").single(), result.tables.single())
    }

    @Test
    fun `constraint names that are constraint keywords keep their names`() {
        // jOOQ itself rejects an unquoted constraint named check, even inline.
        val create = "CREATE TABLE t (id INT, parent_id INT, code INT"
        val keys =
            "CONSTRAINT primary PRIMARY KEY (id), " +
                "CONSTRAINT foreign FOREIGN KEY (parent_id) REFERENCES parent(id), " +
                "CONSTRAINT unique UNIQUE (code)"
        val sql = "$create); ALTER TABLE t ADD ${keys.replace(", CONSTRAINT", ", ADD CONSTRAINT")};"
        val result = parser.parseWithDiagnostics(sql, "POSTGRES")
        assertFalse(result.hasSkippedStatements)
        assertEquals(parser.parse("$create, $keys);", "POSTGRES").single(), result.tables.single())
    }

    @Test
    fun `pg_dump ONLY resolves the qualified table using PostgreSQL casing`() {
        val sql =
            """
            CREATE TABLE public.t (id INT);
            ALTER TABLE ONLY public.T
                ADD CONSTRAINT t_pkey PRIMARY KEY (id);
            """.trimIndent()
        val table = parser.parse(sql, "POSTGRES").single()
        assertEquals(setOf("id"), table.primaryKeyColumns)
    }

    @Test
    fun `a descendant marker after the table name still applies the addition`() {
        val sql =
            """
            CREATE TABLE public.t (id INT, code INT);
            ALTER TABLE public.t * ADD CONSTRAINT t_pkey PRIMARY KEY (id);
            ALTER TABLE ONLY public.t * ADD CONSTRAINT t_code UNIQUE (code);
            """.trimIndent()
        val result = parser.parseWithDiagnostics(sql, "POSTGRES")
        assertFalse(result.hasSkippedStatements)
        val table = result.tables.single()
        assertEquals(setOf("id"), table.primaryKeyColumns)
        assertEquals(listOf("code"), table.uniqueKeys.single().columns)
    }

    @Test
    fun `mixed actions retain only supported constraints in file order`() {
        val sql =
            """
            CREATE TABLE t (x INT, y INT);
            ALTER TABLE t ADD COLUMN ignored INT,
                ADD CONSTRAINT a CHECK (x IN (1, 2)),
                DROP COLUMN y,
                ADD (CONSTRAINT b CHECK (y > 0), CONSTRAINT c UNIQUE (y));
            """.trimIndent()
        val result = parser.parseWithDiagnostics(sql)
        assertFalse(result.hasSkippedStatements)
        val table = result.tables.single()
        assertEquals(listOf("X", "Y"), table.columns.map { it.name })
        assertEquals(listOf("A", "B"), table.checks.map { it.name })
        assertEquals("C", table.uniqueKeys.single().name)
    }

    @Test
    fun `ALTER constraints match inline constraints in file order across qualified tables`() {
        val columns = "id INT, other_id INT, note VARCHAR(40)"
        val constraints =
            listOf(
                "PRIMARY KEY (id)",
                "UNIQUE (other_id, note)",
                "CONSTRAINT fk FOREIGN KEY (other_id) REFERENCES absent(id)",
                "CONSTRAINT ck CHECK (note IN ('a,b', 'c'))",
                "CHECK (other_id IS NOT NULL)",
            )
        val prefix = """CREATE TABLE a."Visit" ($columns);"""
        val table = """b."Visit""""
        val inline = "$prefix CREATE TABLE $table ($columns, ${constraints.joinToString()});"
        val altered =
            buildString {
                append("$prefix CREATE TABLE $table ($columns);")
                for (constraint in constraints) append("ALTER TABLE B.\"Visit\" ADD $constraint;")
            }
        for (dialect in listOf("DEFAULT", "ORACLE", "POSTGRES")) {
            val expected = parser.parse(inline, dialect)
            assertEquals(2, expected.size)
            assertEquals(expected, parser.parse(altered, dialect), dialect)
        }
    }

    @Test
    fun `grouped additions append to existing constraints and ignore column alterations`() {
        val base = "CREATE TABLE t (id INT, code VARCHAR(20), CHECK (id > 0)"
        val keys = "CONSTRAINT pk PRIMARY KEY (id), CONSTRAINT uq UNIQUE (code)"
        val sql = "$base); ALTER TABLE t ADD extra INT; ALTER TABLE t ADD ($keys); ALTER TABLE t DROP COLUMN code;"
        val expected = parser.parse("$base, $keys);").single()
        assertEquals(expected, parser.parse(sql).single())
    }

    @Test
    fun `unsupported named ALTER constraints do not change the exit status`() {
        val create = "CREATE TABLE t (id INT);"
        val sql = "$create ALTER TABLE t ADD CONSTRAINT ex EXCLUDE USING gist (id WITH =);"
        val result = parser.parseWithDiagnostics(sql, "POSTGRES")
        assertFalse(result.hasSkippedStatements)
        assertEquals(parser.parse(create, "POSTGRES"), result.tables)
    }

    @Test
    fun `grouped column additions cannot introduce keys on ignored columns`() {
        val create = "CREATE TABLE t (id INT);"
        val result = parser.parseWithDiagnostics("$create ALTER TABLE t ADD (extra INT PRIMARY KEY);")
        assertFalse(result.hasSkippedStatements)
        assertEquals(parser.parse(create), result.tables)
    }

    @Test
    fun `Oracle ALTERs preserve quoted names and ignore physical clauses`() {
        val sql =
            """
            CREATE TABLE "Case"."T" (id INT, code VARCHAR(20));
            ALTER TABLE "Case"."T" ADD CONSTRAINT "Pk" PRIMARY KEY (id) USING INDEX "IX" ENABLE VALIDATE;
            ALTER TABLE "Case"."T" ADD (CONSTRAINT "Uq" UNIQUE (code) NORELY ENABLE VALIDATE);
            """.trimIndent()
        val result = parser.parseWithDiagnostics(sql, "ORACLE")
        assertFalse(result.hasSkippedStatements)
        val table = result.tables.single()
        assertEquals(setOf("ID"), table.primaryKeyColumns)
        assertEquals("Uq", table.uniqueKeys.single().name)
    }

    @Test
    fun `MySQL escapes and hash comments keep semicolons inside the statement`() {
        val sql =
            """
            CREATE TABLE A (id INT, note VARCHAR(40) DEFAULT 'a\';b');
            # don't split; CREATE TABLE fake (id INT);
            CREATE TABLE B (id INT);
            """.trimIndent()

        val result = parser.parseWithDiagnostics(sql, "MYSQL")
        assertFalse(result.hasSkippedStatements)
        assertEquals(listOf("A", "B"), result.tables.map { it.name.uppercase() })
    }

    @Test
    fun `Oracle slash lines delimit statements outside comments and quoted values`() {
        val sql =
            """
            CREATE TABLE A (id INT)
            /
            CREATE TABLE B (id INT NOT NULL ENABLE VALIDATE) LOGGING
              /
            COMMENT ON COLUMN B.id IS 'before
            /
            after'
            /
            """.trimIndent()

        val result = parser.parseWithDiagnostics(sql, "ORACLE")
        assertFalse(result.hasSkippedStatements)
        assertEquals(listOf("A", "B"), result.tables.map { it.name })
        val table = result.tables.last()
        assertEquals("before\n/\nafter", table.columns.single().comment)
    }

    @Test
    fun `an overflowing precision does not lose the next table`() {
        val sql = "CREATE TABLE A (id NUMBER(9999999999999999999999)); CREATE TABLE B (id INT);"
        val result = parser.parseWithDiagnostics(sql)
        assertTrue(result.hasSkippedStatements)
        assertEquals("B", result.tables.single().name)
    }

    @Test
    fun `Oracle export preserves the same table as hand cleaned DDL`() {
        val cleaned =
            """
            CREATE TABLE "OS_KERN".FALL_FACHRICHTUNG (
                FALL_FACHRICHTID NUMBER(*, 0) NOT NULL,
                GEPLANT CHAR(1 CHAR)
            );
            """.trimIndent()
        val exported =
            """
            CREATE TABLE "OS_KERN".FALL_FACHRICHTUNG (
                FALL_FACHRICHTID NUMBER(*, 0) NOT NULL ENABLE VALIDATE,
                GEPLANT CHAR(1 CHAR)
            ) TABLESPACE "CORE_DATA" LOGGING;
            """.trimIndent()

        for (dialect in listOf("DEFAULT", "ORACLE", "POSTGRES", "MYSQL")) {
            assertEquals(parser.parse(cleaned, dialect).single(), parser.parse(exported, dialect).single(), dialect)
        }
    }

    @TestFactory
    fun `Oracle clauses leave column and key facts intact`() =
        listOf(
            "CREATE TABLE T (A INT NOT NULL ENABLE VALIDATE);",
            "CREATE TABLE T (A INT NOT NULL, PRIMARY KEY (A) NORELY ENABLE VALIDATE);",
            "CREATE TABLE T (A INT NOT NULL, PRIMARY KEY (A) USING INDEX PK_T ENABLE VALIDATE);",
            "CREATE TABLE T (A INT NOT NULL) LOGGING;",
            "CREATE TABLE T (A INT NOT NULL); CREATE INDEX IX ON T(A) TABLESPACE X LOGGING;",
        ).map { sql ->
            dynamicTest(sql) {
                val (tables, skipped) = parser.parseWithDiagnostics(sql, "DEFAULT")
                assertFalse(skipped)
                val table = tables.single()
                assertFalse(table.columns.single().nullable)
                if ("PRIMARY KEY" in sql) assertEquals(setOf("A"), table.primaryKeyColumns)
            }
        }

    @Test
    fun `Postgres dollar quoted comments can contain semicolons and physical keywords`() {
        val sql = "CREATE TABLE T (id INT); COMMENT ON TABLE T IS \$tag\$a; LOGGING\$tag\$;"
        assertEquals("a; LOGGING", parser.parse(sql, "POSTGRES").single().comment)
    }

    @Test
    fun `parses column facts as raw DDL values`() {
        val tables =
            parser.parse(
                """
                CREATE TABLE t (
                    id UUID NOT NULL,
                    note VARCHAR(255),
                    amount NUMERIC(10,2)
                );
                """.trimIndent(),
            )

        assertEquals(1, tables.size)
        val t = tables.first()
        assertEquals("T", t.name)

        val id = t.columns.first { it.name == "ID" }
        assertEquals("UUID", id.sqlType)
        assertFalse(id.nullable)

        val note = t.columns.first { it.name == "NOTE" }
        assertEquals("VARCHAR", note.sqlType)
        assertEquals(255, note.length)
        assertTrue(note.nullable)

        val amount = t.columns.first { it.name == "AMOUNT" }
        assertEquals(10, amount.precision)
        assertEquals(2, amount.scale)
    }

    @Test
    fun `primary key columns are collected as a set`() {
        val tables =
            parser.parse(
                """
                CREATE TABLE t (
                    a INT NOT NULL,
                    b INT NOT NULL,
                    CONSTRAINT pk_t PRIMARY KEY (a, b)
                );
                """.trimIndent(),
            )

        assertEquals(setOf("A", "B"), tables.first().primaryKeyColumns)
    }

    @Test
    fun `foreign key exposes local and target columns as plain strings`() {
        val tables =
            parser.parse(
                """
                CREATE TABLE t (
                    patient_id UUID,
                    CONSTRAINT fk_patient FOREIGN KEY (patient_id) REFERENCES patient(id)
                );
                """.trimIndent(),
            )

        val fk = tables.first().foreignKeys.single()
        assertEquals(listOf("PATIENT_ID"), fk.localColumns)
        assertEquals("PATIENT", fk.targetTable)
        assertEquals(listOf("ID"), fk.targetColumns)
    }

    @Test
    fun `unique key exposes its name and columns`() {
        val tables =
            parser.parse(
                """
                CREATE TABLE t (
                    code VARCHAR(10),
                    CONSTRAINT uq_code UNIQUE (code)
                );
                """.trimIndent(),
            )

        val uk = tables.first().uniqueKeys.single()
        assertEquals("UQ_CODE", uk.name)
        assertEquals(listOf("CODE"), uk.columns)
    }

    @Test
    fun `check IS NOT NULL forces the column into notNullColumns without touching nullable`() {
        val tables =
            parser.parse(
                """
                CREATE TABLE t (
                    note VARCHAR(10),
                    CONSTRAINT chk_note CHECK (note IS NOT NULL)
                );
                """.trimIndent(),
            )

        val t = tables.first()
        assertEquals(setOf("NOTE"), t.notNullColumns)
        assertTrue(t.columns.single().nullable, "SqlColumn.nullable doit rester un fait DDL pur")
    }

    @Test
    fun `check condition text is rendered dialect-faithfully, not raw toString`() {
        val tables =
            parser.parse(
                """
                CREATE TABLE t (
                    some_date DATE,
                    CONSTRAINT c1 CHECK (TRUNC(some_date, 'MM') = some_date)
                );
                """.trimIndent(),
            )

        val check = tables.first().checks.single()
        assertEquals("C1", check.name)
        assertEquals("date_trunc('month', SOME_DATE) = SOME_DATE", check.conditionText)
    }

    @Test
    fun `table and column comments are attached`() {
        val tables =
            parser.parse(
                """
                CREATE TABLE t (
                    note VARCHAR(10)
                );
                COMMENT ON TABLE t IS 'Table comment';
                COMMENT ON COLUMN t.note IS 'Column comment';
                """.trimIndent(),
            )

        val t = tables.first()
        assertEquals("Table comment", t.comment)
        assertEquals("Column comment", t.columns.single().comment)
    }

    @Test
    fun `checks list is unfiltered - IS NOT NULL checks also appear as checks`() {
        val tables =
            parser.parse(
                """
                CREATE TABLE t (
                    note VARCHAR(10),
                    CONSTRAINT chk_note CHECK (note IS NOT NULL)
                );
                """.trimIndent(),
            )

        assertEquals(1, tables.first().checks.size)
    }

    @Test
    fun `anonymous CHECK has a null name, not an empty string`() {
        val tables =
            parser.parse(
                """
                CREATE TABLE t (
                    a INT,
                    CHECK (a > 0)
                );
                """.trimIndent(),
            )

        assertNull(
            tables
                .first()
                .checks
                .single()
                .name,
        )
    }

    @Test
    fun `anonymous UNIQUE has a null name, not an empty string`() {
        val tables =
            parser.parse(
                """
                CREATE TABLE t (
                    code VARCHAR(10) UNIQUE
                );
                """.trimIndent(),
            )

        assertNull(
            tables
                .first()
                .uniqueKeys
                .single()
                .name,
        )
    }
}
