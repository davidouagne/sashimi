package fr.aphp.sashimi.parser

import jakarta.enterprise.context.ApplicationScoped
import org.jooq.SQLDialect
import org.jooq.Table
import org.jooq.TableField
import org.jooq.impl.DSL
import org.jooq.impl.ParserException
import org.jooq.impl.QOM
import org.jooq.impl.QOM.IsNotNull
import org.slf4j.LoggerFactory

/**
 * Parses a SQL (DDL) file with the jOOQ parser and returns the [SqlTable]s
 * it describes — see `CONTEXT.md` and ticket #3 of wayfinder map #1.
 *
 * All traversal of jOOQ's QOM (`$tableElements()`, `$condition()`…) happens
 * here, once: [fr.aphp.sashimi.mapper.StructureDefinitionMapper] only ever
 * works on this domain model afterwards.
 *
 * @param sql         SQL content to parse (one or more statements separated by `;`).
 * @param dialectName ORACLE or a jOOQ dialect name (case-insensitive). Default value: `"DEFAULT"`.
 * @return Tables from all successfully parsed statements.
 */
@ApplicationScoped
class SqlTableParser {
    private val log = LoggerFactory.getLogger(SqlTableParser::class.java)

    // Dialect-faithful rendering of CHECK condition text: see InvariantText,
    // whose TRUNC(...) fix specifically depends on the POSTGRES rendering.
    private val postgres = DSL.using(SQLDialect.POSTGRES)

    fun parse(
        sql: String,
        dialectName: String = "DEFAULT",
    ): List<SqlTable> = parseWithDiagnostics(sql, dialectName).tables

    data class ParseResult(
        val tables: List<SqlTable>,
        val hasSkippedStatements: Boolean,
    )

    fun parseWithDiagnostics(
        sql: String,
        dialectName: String,
    ): ParseResult {
        val isOracle = dialectName.equals("ORACLE", ignoreCase = true)
        val dialect =
            runCatching { if (isOracle) SQLDialect.DEFAULT else SQLDialect.valueOf(dialectName.uppercase()) }
                .getOrElse {
                    log.warn("Unknown dialect '$dialectName', falling back to DEFAULT")
                    SQLDialect.DEFAULT
                }

        val script = DdlScript(sql)
        if (script.ignored.isNotEmpty()) {
            log.warn("Ignored Oracle physical clauses: ${script.ignored.joinToString()}")
        }
        val parser = DSL.using(dialect).parser()
        var skipped = false
        val queries =
            script.statements.flatMap { statement ->
                try {
                    parser.parse(statement.sql).`$queries`().toList()
                } catch (e: ParserException) {
                    skipped = true
                    logSkipped(sql, statement, e)
                    emptyList()
                }
            }

        val comments = queries.filterIsInstance<QOM.CommentOn>()
        val tables =
            queries
                .filterIsInstance<QOM.CreateTable>()
                .map { toSqlTable(it, comments, dateIncludesTime = isOracle) }
        return ParseResult(tables, skipped)
    }

    private fun logSkipped(
        sql: String,
        statement: DdlScript.Statement,
        error: ParserException,
    ) {
        val offset = statement.offset + error.position()
        val line = sql.subSequence(0, statement.offset).count { it == '\n' } + error.line()
        val column = offset - sql.lastIndexOf('\n', offset - 1)
        val table = statement.table?.let { " for table $it" }.orEmpty()
        val message =
            error.message
                .orEmpty()
                .replaceFirst("[${error.line()}:${error.column()}]", "[$line:$column]")
                .replace(Regex("[\\r\\n]+"), " ")
        log.error("SQL statement$table skipped: $message")
    }

    // ─────────────────────────────────────────────────────────────────────────

    private fun toSqlTable(
        ct: QOM.CreateTable,
        comments: List<QOM.CommentOn>,
        dateIncludesTime: Boolean,
    ): SqlTable {
        val table = ct.`$table`()
        val elements = ct.`$tableElements`()
        val fields = elements.filterIsInstance<TableField<*, *>>()
        val checkConstraints = elements.filterIsInstance<QOM.Check>()

        val notNullColumns: Set<String> =
            checkConstraints
                .map { it.`$condition`() }
                .filterIsInstance<IsNotNull>()
                .map { it.`$field`().name }
                .toSet()

        val primaryKeyColumns: Set<String> =
            elements
                .filterIsInstance<QOM.PrimaryKey>()
                .flatMap { pk -> pk.`$fields`().map { it.name } }
                .toSet()

        val foreignKeys = elements.filterIsInstance<QOM.ForeignKey>().map(::toSqlForeignKey)

        val uniqueKeys: List<SqlUniqueKey> =
            elements
                .filterIsInstance<QOM.UniqueKey>()
                .map { uk ->
                    SqlUniqueKey(
                        name = uk.name.takeIf { it.isNotBlank() },
                        columns = uk.`$fields`().map { it.name },
                    )
                }

        val checks: List<SqlCheckConstraint> =
            checkConstraints.map { check ->
                SqlCheckConstraint(
                    // check.$name().last() returns "" (not null) for an anonymous CHECK
                    name = check.`$name`().last()?.takeIf { it.isNotBlank() },
                    conditionText = postgres.render(check.`$condition`()),
                )
            }

        val columns: List<SqlColumn> =
            fields.map { field ->
                SqlColumn(
                    name = field.name,
                    sqlType = field.dataType.typeName.uppercase(),
                    length = field.dataType.length(),
                    precision = field.dataType.precision(),
                    scale = field.dataType.scale(),
                    nullable = field.dataType.nullability().nullable(),
                    comment = fieldComment(table, field, comments),
                )
            }

        return SqlTable(
            name = table.qualifiedName.unquotedName().toString(),
            comment = tableComment(table, comments),
            columns = columns,
            primaryKeyColumns = primaryKeyColumns,
            foreignKeys = foreignKeys,
            uniqueKeys = uniqueKeys,
            checks = checks,
            notNullColumns = notNullColumns,
            dateIncludesTime = dateIncludesTime,
        )
    }

    private fun toSqlForeignKey(fk: QOM.ForeignKey): SqlForeignKey =
        SqlForeignKey(
            localColumns = fk.`$fields`().map { it.name },
            targetTable =
                fk
                    .`$referencesTable`()
                    .qualifiedName
                    .unquotedName()
                    .toString(),
            targetColumns = fk.`$referencesFields`().map { it.unqualifiedName.unquotedName().toString() },
        )

    private fun tableComment(
        table: Table<*>,
        comments: List<QOM.CommentOn>,
    ): String? =
        comments
            .firstOrNull { comment -> comment.`$table`()?.qualifiedName == table.qualifiedName }
            ?.`$comment`()
            ?.comment
            ?.takeIf { it.isNotBlank() }

    private fun fieldComment(
        table: Table<*>,
        field: TableField<*, *>,
        comments: List<QOM.CommentOn>,
    ): String? =
        comments
            .firstOrNull { comment ->
                comment.`$field`()?.qualifiedName?.toString() == "${table.qualifiedName}.${field.qualifiedName}"
            }?.`$comment`()
            ?.comment
            ?.takeIf { it.isNotBlank() }
}
