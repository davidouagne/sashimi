package fr.aphp.sashimi.adapter.jooq

import fr.aphp.sashimi.application.DdlParser
import fr.aphp.sashimi.application.ParseResult
import fr.aphp.sashimi.domain.sql.CheckCondition
import fr.aphp.sashimi.domain.sql.SourceDialect
import fr.aphp.sashimi.domain.sql.SqlCheckConstraint
import fr.aphp.sashimi.domain.sql.SqlColumn
import fr.aphp.sashimi.domain.sql.SqlForeignKey
import fr.aphp.sashimi.domain.sql.SqlTable
import fr.aphp.sashimi.domain.sql.SqlUniqueExpression
import fr.aphp.sashimi.domain.sql.SqlUniqueKey
import jakarta.enterprise.context.ApplicationScoped
import org.jooq.Constraint
import org.jooq.Name
import org.jooq.Parser
import org.jooq.Queries
import org.jooq.SQLDialect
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
 * here, once: [fr.aphp.sashimi.domain.mapping.StructureDefinitionMapper] only ever
 * works on this domain model afterwards.
 *
 * @param sql         SQL content to parse (one or more statements separated by `;`).
 * @param dialectName ORACLE or a jOOQ dialect name (case-insensitive). Default value: `"DEFAULT"`.
 * @return Tables from all successfully parsed statements.
 */
@ApplicationScoped
class SqlTableParser : DdlParser {
    private val log = LoggerFactory.getLogger(SqlTableParser::class.java)

    // Preserve the rendering used by existing anonymous invariant keys (ADR-0005).
    private val postgres = DSL.using(SQLDialect.POSTGRES)

    fun parse(
        sql: String,
        dialectName: String = "DEFAULT",
    ): List<SqlTable> = parseWithDiagnostics(sql, dialectName).tables

    /** Returns the same tables as [parse] and reports whether any statement was skipped after a parse error. */
    override fun parseWithDiagnostics(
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

        val parser = DSL.using(dialect).parser()
        val sourceDialect = dialect.sourceDialect(isOracle)
        val script = DdlScript(sql, dialect, sourceDialect) { !isOracle || parser.canReadCondition(it) }
        var skipped = false
        val skippedTables = mutableSetOf<Name>()
        val definitions = TableDefinitions(skippedTables, script, log::debug)
        val comments = SqlComments()
        script.losses.mapNotNullTo(skippedTables) { loss -> loss.table?.let(parser::parseName) }
        for (statement in script.statements) {
            val parsed =
                parser.tryParse(statement.sql).getOrElse { error ->
                    logSkipped(sql, statement, error)
                    statement.addedColumns.forEach(script::forgetLossesOf)
                    skipped = true
                    val table = statement.table.takeIf { statement.role == DdlScript.Role.TABLE }
                    table?.let { skippedTables.add(parser.parseName(it)) }
                    continue
                }
            for (query in parsed.`$queries`()) {
                when (query) {
                    is QOM.CreateTable -> definitions.accept(query, statement)
                    is QOM.CommentOn ->
                        comments.add(
                            query,
                            statement.commentTarget,
                            statement.offset,
                            isConstraint = statement.role == DdlScript.Role.CONSTRAINT_COMMENT,
                        )
                }
            }
        }
        definitions.placeIndexes()

        comments.resolveTables(definitions)
        val tables = definitions.tables.map { definitions.toSqlTable(it, comments, sourceDialect) }
        comments.warnUnused(skippedTables, script::lose)
        reportDropped(sql, script)
        return ParseResult(tables, skipped, skippedTables.mapTo(mutableSetOf()) { it.unquotedName().toString() })
    }

    private fun SQLDialect.sourceDialect(isOracle: Boolean): SourceDialect =
        when {
            isOracle -> SourceDialect.ORACLE
            this == SQLDialect.MYSQL -> SourceDialect.MYSQL
            else -> SourceDialect.DEFAULT
        }

    /** Knowledge Losses and Physical Details never affect the exit code (ADR-0008). */
    private fun reportDropped(
        sql: String,
        script: DdlScript,
    ) {
        for (loss in script.losses.sortedBy { it.offset }) {
            log.warn("Knowledge Loss at ${sql.locationOf(loss.offset)}: ${loss.message}")
        }
        for (offset in script.suspects) {
            val location = sql.locationOf(offset)
            log.warn("Discarded statement at $location may hide a CREATE TABLE: check its separator and quotes")
        }
        if (script.physicalDetails.isNotEmpty()) {
            log.info("Ignored Physical Details: ${script.physicalDetails.joinToString()}")
        }
    }

    private fun logSkipped(
        sql: String,
        statement: DdlScript.Statement,
        error: Throwable,
    ) {
        val offset =
            if (error is ParserException) {
                statement.sourceOffset(error.position()).coerceAtMost(sql.length)
            } else {
                statement.offset
            }
        val location = sql.locationOf(offset)
        val table = statement.table?.let { " for table $it" }.orEmpty()
        val detail = (error.message ?: error.javaClass.simpleName).replace(Regex("[\\r\\n]+"), " ")
        val message =
            if (error is ParserException) {
                detail.replaceFirst("[${error.line()}:${error.column()}]", location)
            } else {
                "statement starting at $location $detail"
            }
        log.error("SQL statement$table skipped: $message")
    }

    // ─────────────────────────────────────────────────────────────────────────

    private fun TableDefinitions.toSqlTable(
        ct: QOM.CreateTable,
        comments: SqlComments,
        dialect: SourceDialect,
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

        val commentOf = { constraint: Constraint ->
            constraint.`$name`().takeIf { !it.last().isNullOrBlank() }?.let {
                comments.attachToConstraint(table.qualifiedName, it)
            }
        }
        val (expressions, checks) = checkConstraints.partition { sourceOf(it)?.isUniqueness == true }
        val foreignKeys =
            elements
                .filterIsInstance<QOM.ForeignKey>()
                .map { toSqlForeignKey(it, table.qualifiedName, commentOf(it)) }

        val declaredKeys = elements.filterIsInstance<QOM.UniqueKey>().map { it.toSqlUniqueKey(commentOf(it)) }
        val serials = fields.filter { dialect == SourceDialect.MYSQL && it.dataType.isMySqlSerial() }

        val columns: List<SqlColumn> =
            fields.map { field ->
                val columnName = table.qualifiedName.append(field.qualifiedName)
                val dataType = if (field in serials) mySqlSerial else field.dataType
                val typeName = dataType.typeName.uppercase()
                SqlColumn(
                    name = field.name,
                    sqlType = if (dialect == SourceDialect.ORACLE) typeName.standardTypeName() else typeName,
                    length = dataType.length(),
                    precision = dataType.actualPrecision(),
                    scale = dataType.scale(),
                    nullable = dataType.nullability().nullable(),
                    comment = comments.attachToColumn(columnName),
                )
            }

        return SqlTable(
            name = table.qualifiedName.unquotedName().toString(),
            comment = comments.attachToTable(table.qualifiedName),
            columns = columns,
            primaryKeyColumns = primaryKeyColumns,
            primaryKeyComment = elements.filterIsInstance<QOM.PrimaryKey>().firstNotNullOfOrNull(commentOf),
            foreignKeys = foreignKeys,
            uniqueKeys = declaredKeys + serials.serialKeys(declaredKeys, primaryKeyColumns),
            uniqueExpressions =
                expressions.map { SqlUniqueExpression(it.name.ifBlank { null }, sourceOf(it)?.text.orEmpty()) },
            checks = checks.map { toSqlCheck(it, commentOf(it)) },
            notNullColumns = notNullColumns,
            dateIncludesTime = dialect == SourceDialect.ORACLE,
            sourceDialect = dialect,
        )
    }

    private fun TableDefinitions.toSqlCheck(
        check: QOM.Check,
        comment: String?,
    ): SqlCheckConstraint {
        val source = sourceOf(check)
        val opaque = source?.takeUnless { it.readable }
        return SqlCheckConstraint(
            name = check.`$name`().last()?.takeIf { it.isNotBlank() },
            conditionText = opaque?.text ?: postgres.render(check.`$condition`()),
            sourceText = source?.text,
            condition =
                if (opaque == null) {
                    check.`$condition`().toCheckCondition()
                } else {
                    CheckCondition.Unsupported("condition jOOQ cannot read")
                },
            comment = comment,
        )
    }

    private fun TableDefinitions.toSqlForeignKey(
        fk: QOM.ForeignKey,
        referencing: Name,
        comment: String?,
    ): SqlForeignKey {
        val resolution = resolve(fk.`$referencesTable`().qualifiedName, offsetOf(fk), referencing)
        return SqlForeignKey(
            localColumns = fk.`$fields`().map { it.name },
            targetTable = resolution.name.unquotedName().toString(),
            ambiguousTarget = resolution is TableResolution.Ambiguous,
            targetColumns = fk.`$referencesFields`().map { it.unqualifiedName.unquotedName().toString() },
            comment = comment,
        )
    }
}

private fun QOM.UniqueKey.toSqlUniqueKey(comment: String?) =
    SqlUniqueKey(name.takeIf { it.isNotBlank() }, `$fields`().map { it.name }, comment)

/** The 1-based `[line:column]` of [offset]. */
private fun String.locationOf(offset: Int): String {
    val line = subSequence(0, offset).count { it == '\n' } + 1
    return "[$line:${offset - lastIndexOf('\n', offset - 1)}]"
}

private fun Parser.canReadCondition(sql: String): Boolean = attempt { parseCondition(sql) }.isSuccess

private fun Parser.tryParse(sql: String): Result<Queries> = attempt { parse(sql) }

private fun <T> attempt(parse: () -> T): Result<T> =
    try {
        Result.success(parse())
    } catch (e: ParserException) {
        Result.failure(e)
    } catch (e: NumberFormatException) {
        Result.failure(e)
    }
