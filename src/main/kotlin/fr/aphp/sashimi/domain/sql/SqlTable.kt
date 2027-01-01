package fr.aphp.sashimi.domain.sql

/**
 * SQL side of the domain model (see wayfinder map #1, ticket #3): what the DDL
 * adapter builds from the DDL, fully resolved — the mapper never depends on
 * `org.jooq.impl.QOM.*`. Detailed vocabulary in `CONTEXT.md`
 * (SQL Table, SQL Column, Not-Null-Forcing Column…).
 */
data class SqlTable(
    val name: String,
    val comment: String?,
    val columns: List<SqlColumn>,
    val primaryKeyColumns: Set<String>,
    val foreignKeys: List<SqlForeignKey>,
    val uniqueKeys: List<SqlUniqueKey>,
    val checks: List<SqlCheckConstraint>,
    val notNullColumns: Set<String>,
    val dateIncludesTime: Boolean = false,
    val sourceDialect: SourceDialect = SourceDialect.DEFAULT,
    val uniqueExpressions: List<SqlUniqueExpression> = emptyList(),
    val primaryKeyComment: String? = null,
) {
    /** The columns that never hold NULL, see [columnsNeverNull]. */
    val mandatoryColumns: Set<String> =
        columnsNeverNull(columns.filterNot { it.nullable }.map { it.name }, notNullColumns, primaryKeyColumns)
}

/** A column is mandatory when it is [notNull], [forced] by a CHECK, or a member of the [primaryKey]. */
fun columnsNeverNull(
    notNull: Collection<String>,
    forced: Collection<String>,
    primaryKey: Collection<String>,
): Set<String> = notNull.toSet() + forced + primaryKey

/** Pure DDL fact: [nullable] is never merged here with the other reasons of [SqlTable.mandatoryColumns]. */
data class SqlColumn(
    val name: String,
    val sqlType: String,
    val length: Int,
    val precision: Int,
    val scale: Int,
    val nullable: Boolean,
    val comment: String?,
)

data class SqlForeignKey(
    val localColumns: List<String>,
    val targetTable: String,
    val targetColumns: List<String>,
    val ambiguousTarget: Boolean = false,
    val comment: String? = null,
)

data class SqlUniqueKey(
    val name: String?,
    val columns: List<String>,
    val comment: String? = null,
)

/** A uniqueness that no set of columns can express: a unique index on an expression, or on some rows only. */
data class SqlUniqueExpression(
    val name: String?,
    val sourceText: String,
)

/**
 * [sourceText] preserves the DDL condition for documentation. [conditionText] is
 * the PostgreSQL rendering retained for stable anonymous keys and fallback text,
 * or the source text of a condition the parser cannot read (ADR-0005).
 */
data class SqlCheckConstraint(
    val name: String?,
    val conditionText: String,
    val sourceText: String? = null,
    val condition: CheckCondition = CheckCondition.Unsupported("condition unavailable"),
    val comment: String? = null,
)
