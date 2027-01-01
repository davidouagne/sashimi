package fr.aphp.sashimi.domain.mapping

import fr.aphp.sashimi.domain.sql.SqlColumn
import fr.aphp.sashimi.domain.sql.SqlForeignKey
import fr.aphp.sashimi.domain.sql.SqlTable
import fr.aphp.sashimi.domain.sql.SqlUniqueKey
import org.hl7.fhir.r4.model.BooleanType
import org.hl7.fhir.r4.model.CodeType
import org.hl7.fhir.r4.model.ElementDefinition
import org.hl7.fhir.r4.model.ElementDefinition.TypeRefComponent
import org.hl7.fhir.r4.model.Enumerations.PublicationStatus
import org.hl7.fhir.r4.model.Extension
import org.hl7.fhir.r4.model.IntegerType
import org.hl7.fhir.r4.model.StringType
import org.hl7.fhir.r4.model.StructureDefinition
import org.hl7.fhir.r4.model.StructureDefinition.StructureDefinitionKind
import org.hl7.fhir.r4.model.StructureDefinition.TypeDerivationRule
import org.hl7.fhir.r4.model.Type
import org.slf4j.LoggerFactory

/** Common base for validation failures detected during mapping (see #11, #14). */
abstract class MappingValidationException(
    message: String,
) : IllegalStateException(message)

/** Thrown when a SQL table produces two CHECK constraints whose resolved FHIR key is identical. */
class DuplicateConstraintKeyException(
    message: String,
) : MappingValidationException(message)

/** Thrown when two SQL tables in the same run produce the same StructureDefinition id. */
class DuplicateStructureDefinitionIdException(
    message: String,
) : MappingValidationException(message)

/** Thrown when a SQL table produces two Unique Keys whose resolved name (explicit or fallback) is identical. */
class DuplicateUniqueKeyNameException(
    message: String,
) : MappingValidationException(message)

/** A table that could not be mapped: its [SqlTable.name] and the cause of the failure (see #16). */
data class TableMappingFailure(
    val tableName: String,
    val exception: MappingValidationException,
)

/**
 * Result of a [StructureDefinitionMapper.map] call: partial success is allowed (#16) — a failing
 * table does not prevent the other tables in the same run from being mapped and written.
 */
data class MappingResult(
    val successes: List<StructureDefinition>,
    val failures: List<TableMappingFailure>,
)

private val log = LoggerFactory.getLogger(StructureDefinitionMapper::class.java)

// Fall back to the rendered condition rather than fail the table (ADR-0005).
private fun invariantDescription(
    key: String,
    sourceText: String?,
    normalizedCondition: String,
): String =
    sourceText ?: normalizedCondition.also {
        log.debug("CHECK source unavailable for {}, using rendered SQL", key)
    }

/** The comment on a constraint comes first, on one line, and its SQL stays recognisable. */
private fun String.withComment(comment: String?): String =
    if (comment.isNullOrBlank()) this else "${comment.lines().joinToString(" ")} (SQL: $this)"

/** `.uniqueKeyName` holds a single name, so only the first Unique Key of a column is written. */
private fun uniqueKeyOf(
    table: SqlTable,
    column: SqlColumn,
): SqlUniqueKey? {
    val keys = table.uniqueKeys.filter { column.name in it.columns }
    if (keys.size > 1) {
        val names = keys.map(::uniqueKeyName)
        val link = "only linked to Unique Key ${names.first()}, not to ${names.drop(1).joinToString()}"
        log.warn("Knowledge Loss: Table '${table.name}': column ${column.name} is $link")
    }
    return keys.firstOrNull()
}

/**
 * Transforms each [SqlTable] (already fully resolved by
 * the DDL adapter) into a HAPI FHIR R4 [StructureDefinition].
 *
 * | DDL source          | FHIR target                                                          |
 * |----------------------|----------------------------------------------------------------------|
 * | Column + type         | ElementDefinition with a primitive FHIR type (column with no fact)  |
 * | Column + facts        | BackboneElement ElementDefinition, children `.value`/`.isPrimaryKey`/`.uniqueKeyName`/`.precision`/`.scale`/`.fkN.*` (see `docs/backbone-element-migration-spec.md`) |
 * | NOT NULL              | min = 1                                                               |
 * | NULL                  | min = 0                                                               |
 * | PRIMARY KEY            | BackboneElement child `.isPrimaryKey: boolean`                       |
 * | FOREIGN KEY            | BackboneElement group `.fkN.reference: Reference(target SD)` + `.fkN.targetColumn: string` |
 * | UNIQUE KEY             | BackboneElement child `.uniqueKeyName: string`                       |
 * | CHECK IS NOT NULL      | reinforces cardinality to min = 1                                    |
 * | Precision/scale        | BackboneElement children `.precision: integer` / `.scale: integer`  |
 */
class StructureDefinitionMapper {
    companion object {
        const val BASE_URL = "https://interop.aphp.fr/fhir/StructureDefinition"
        const val STUB_DESCRIPTION = "Stub: referenced by a foreign key, not in the input DDL"
    }

    /**
     * Maps each table independently: a failing table (ambiguous CHECK/UNIQUE constraint, or an
     * sdId collision with another table) does not prevent the other tables in the run from being
     * mapped (partial success, see ticket #16). An sdId collision between two otherwise-valid
     * tables excludes both (neither is more "at fault" than the other), not just one of the two.
     */
    fun map(tables: List<SqlTable>): MappingResult {
        val failures = mutableListOf<TableMappingFailure>()
        val mappedTables = mutableListOf<SqlTable>()
        val mappedDefinitions = mutableListOf<StructureDefinition>()
        tables.forEach { table ->
            try {
                mappedDefinitions += mapTable(table)
                mappedTables += table
            } catch (e: MappingValidationException) {
                failures += TableMappingFailure(table.name, e)
            }
        }

        // Two tables must never produce the same StructureDefinition id: the second .fsh file
        // would silently overwrite the first (see ticket #14).
        val mappedPairs = mappedTables.zip(mappedDefinitions)
        val firstTableNameById = mutableMapOf<String, String>()
        val collisionExceptionByTableName = mutableMapOf<String, DuplicateStructureDefinitionIdException>()
        mappedPairs.forEach { (table, sd) ->
            val previousTableName = firstTableNameById.putIfAbsent(sd.id, table.name)
            if (previousTableName != null) {
                val exception =
                    DuplicateStructureDefinitionIdException(
                        "Tables '$previousTableName' and '${table.name}' produce the same FHIR identifier " +
                            "'${sd.id}' — rename one of them to resolve the ambiguity.",
                    )
                // putIfAbsent (not +=): the same table can appear as "previous" for several
                // successive collisions (a group of 3+ tables) or coincide with itself (two
                // strictly identically-named tables) — one TableMappingFailure per table name, not a duplicate.
                collisionExceptionByTableName.putIfAbsent(previousTableName, exception)
                collisionExceptionByTableName.putIfAbsent(table.name, exception)
            }
        }
        collisionExceptionByTableName.forEach { (tableName, exception) ->
            failures += TableMappingFailure(tableName, exception)
        }

        val mapped = mappedPairs.filter { (table, _) -> table.name !in collisionExceptionByTableName }
        val successes = mapped.map { (_, sd) -> sd }

        // Only tables that mapped count: a failed table already has its own ERROR.
        val translated =
            successes.sumOf { sd ->
                sd.differential.elementFirstRep.constraint
                    .count { it.hasExpression() }
            }
        val total = mapped.sumOf { (table, _) -> table.checks.size }
        log.info("{} of {} CHECK constraints translated to FHIRPath", translated, total)
        return MappingResult(successes, failures)
    }

    // ─────────────────────────────────────────────────────────────────────────

    fun mapMissingTargets(
        tables: List<SqlTable>,
        skippedTables: Set<String> = emptySet(),
    ): List<StructureDefinition> {
        val inputTableNames = tables.mapTo(mutableSetOf()) { it.name.toPascalCase() }
        skippedTables.mapTo(inputTableNames) { it.toPascalCase() }
        val targets = linkedMapOf<String, StubTarget>()
        for (table in tables) {
            for (fk in table.foreignKeys) {
                val name = fk.targetTable.toPascalCase()
                if (fk.ambiguousTarget || name in inputTableNames) continue
                targets.getOrPut(name) { StubTarget(fk.targetTable) }.addColumns(table, fk) {
                    sqlTypeToFhirType(it.sqlType, table.dateIncludesTime)
                }
            }
        }
        return targets.values.map { target ->
            logicalModel(target.table, STUB_DESCRIPTION).apply {
                differential.addElement(rootElement(name))
                target.columns.forEach { (column, source) ->
                    val text = ColumnTexts(source.name).column(target.table)
                    differential.addElement(createElement("$name.$column", source.type, text))
                }
            }
        }
    }

    private fun mapTable(table: SqlTable): StructureDefinition {
        val sd = logicalModel(table.name, table.comment)
        val sdName = sd.name

        // Two UNIQUE constraints (named and/or anonymous) must never resolve to the same name: that
        // would be two distinct constraints rendered indistinguishable in the generated FSH (same
        // pattern as #11 for CHECK keys, applied here to Unique Keys — see ticket #15).
        val seenUniqueKeyNames = mutableSetOf<String>()
        table.uniqueKeys.forEach { uniqueKey ->
            val name = uniqueKeyName(uniqueKey)
            seenUniqueKeyNames.addOrThrow(name) {
                DuplicateUniqueKeyNameException(
                    "Table '${table.name}': several UNIQUE constraints produce the same name " +
                        "'$name' — rename them explicitly to resolve the ambiguity.",
                )
            }
        }

        val contexts = buildColumnContexts(table)
        val translator = CheckTranslator(contexts.associateBy { it.column.name }, table.sourceDialect)

        // Root element + CHECK invariants
        val rootEl =
            rootElement(sdName).apply {
                var anonymousCheckIndex = 0
                val seenCheckKeys = mutableSetOf<String>()
                table.checks.forEach { check ->
                    val normalizedCondition = InvariantText.normalize(check.conditionText)
                    // Content-based anonymous fallback (stable against DDL reordering, see ticket #12);
                    // the positional index is now only a last resort, if the normalized condition
                    // itself reduces to nothing (see ticket #13).
                    val key =
                        check.name?.toConstraintKey()?.takeIf { it.isNotBlank() }
                            ?: normalizedCondition.toConstraintKey().takeIf { it.isNotBlank() }?.let { "chk-$it" }
                            ?: run {
                                anonymousCheckIndex++
                                "chk-${sdName.lowercase()}-$anonymousCheckIndex"
                            }

                    // Two CHECK constraints (named and/or anonymous) must never produce the same FHIR
                    // key: that would be two distinct invariants silently merged into one (see ticket #11).
                    seenCheckKeys.addOrThrow(key) {
                        DuplicateConstraintKeyException(
                            "Table '${table.name}': several CHECK constraints produce the same FHIR key " +
                                "'$key' — rename them explicitly to resolve the ambiguity.",
                        )
                    }

                    addConstraint(
                        ElementDefinition.ElementDefinitionConstraintComponent().apply {
                            this.key = key
                            expression =
                                translator.translate(check.condition) { reason ->
                                    log.debug("CHECK {}.{} not translated: {}", table.name, key, reason)
                                }
                            severity =
                                if (hasExpression()) {
                                    ElementDefinition.ConstraintSeverity.ERROR
                                } else {
                                    ElementDefinition.ConstraintSeverity.WARNING
                                }
                            human =
                                invariantDescription(key, check.sourceText, normalizedCondition)
                                    .withComment(check.comment)
                        },
                    )
                }
                addUniqueExpressions(table, seenCheckKeys)
            }
        sd.differential.addElement(rootEl)

        // One or more ElementDefinitions per column (BackboneElement + children if the column
        // carries at least one fact), context precomputed in a single pass
        contexts.forEach { context ->
            buildColumnElements(context, sdName).forEach { sd.differential.addElement(it) }
        }
        return sd
    }

    /** A uniqueness no column can carry is documented by an Invariant of its own. */
    private fun ElementDefinition.addUniqueExpressions(
        table: SqlTable,
        seenKeys: MutableSet<String>,
    ) {
        for (unique in table.uniqueExpressions) {
            val base = unique.name?.toConstraintKey()?.ifBlank { null } ?: unique.sourceText.toConstraintKey()
            // An index may legally have the name of a constraint, so a number tells them apart.
            val key = (sequenceOf(base) + generateSequence(2) { it + 1 }.map { "$base-$it" }).first(seenKeys::add)
            addConstraint(
                ElementDefinition.ElementDefinitionConstraintComponent().apply {
                    this.key = key
                    severity = ElementDefinition.ConstraintSeverity.WARNING
                    human = unique.sourceText
                },
            )
        }
    }

    // ─────────────────────────────────────────────────────────────────────────

    /** All facts about a column (cardinality, PK, FK, unique) resolved in a single pass over [SqlTable]. */
    internal data class ColumnContext(
        val tableName: String,
        val column: SqlColumn,
        val fhirType: String,
        val min: Int,
        val max: String,
        val isPrimaryKey: Boolean,
        val foreignKeys: List<SqlForeignKey>,
        val uniqueKey: SqlUniqueKey?,
        val primaryKeyComment: String? = null,
    ) {
        val elementName = column.name.toCamelCase()
        val wrapped = isPrimaryKey || foreignKeys.isNotEmpty() || uniqueKey != null || column.precision > 0
    }

    private fun buildColumnContexts(table: SqlTable): List<ColumnContext> =
        table.columns.map { column ->
            val forcedNotNull = column.name in table.notNullColumns
            ColumnContext(
                tableName = table.name,
                column = column,
                fhirType = sqlTypeToFhirType(column.sqlType, table.dateIncludesTime),
                min = if (forcedNotNull || !column.nullable) 1 else 0,
                max = "1",
                isPrimaryKey = column.name in table.primaryKeyColumns,
                // The positionally-corresponding target column (see ticket #10) is no longer carried
                // here: since the BackboneElement migration (#20/#21), `.fkN.targetColumn` is declared
                // with no fixed value (see `docs/backbone-element-migration-spec.md`), so it's no longer read.
                foreignKeys = table.foreignKeys.filter { column.name in it.localColumns },
                uniqueKey = uniqueKeyOf(table, column),
                primaryKeyComment = table.primaryKeyComment,
            )
        }

    /**
     * One or more [ElementDefinition]s for a column: a single primitive element if it carries no
     * structural fact, otherwise a `BackboneElement` wrapper followed by its children (in the
     * order `.value`, `.isPrimaryKey`, `.uniqueKeyName`, `.precision`, `.scale`, `.fkN.*` — see
     * `docs/backbone-element-migration-spec.md`, resolutions #20/#21 of wayfinder map #18).
     */
    private fun buildColumnElements(
        context: ColumnContext,
        parentPath: String,
    ): List<ElementDefinition> {
        val column = context.column
        val elementPath = "$parentPath.${context.elementName}"
        val texts = ColumnTexts(column.name)
        val columnText = texts.column(context.tableName, column.comment)
        if (!context.wrapped) return listOf(buildPrimitiveElement(context, elementPath, columnText))

        val elements = mutableListOf<ElementDefinition>()

        elements +=
            ElementDefinition().apply {
                columnText.applyTo(this)
                id = elementPath
                path = elementPath
                min = context.min
                max = context.max
                addType(TypeRefComponent().apply { code = "BackboneElement" })
            }

        // `.value` carries the original scalar value, in the same form as an unwrapped primitive
        // element — omitted on an FK column, whose `.fkN.reference`(s) already play that role
        // (see resolution #21).
        if (context.foreignKeys.isEmpty()) {
            elements += buildPrimitiveElement(context, "$elementPath.value", texts.value)
        }

        // Every fact below is known at mapping time (resolved from the DDL) and constant for every
        // row of the column: it is fixed via an Assignment Rule, on top of its declaration — same
        // logic as the former extension (`^extension[=].value... = ...`), not just its shape. Only
        // `.value` and `.fkN.reference` remain without a fixed value: those are per-record data,
        // not schema facts.
        if (context.isPrimaryKey) {
            val text = texts.primaryKey.withComment(context.primaryKeyComment)
            elements += createElement("$elementPath.isPrimaryKey", "boolean", text, BooleanType(true))
        }

        context.uniqueKey?.let {
            val fixedName = StringType(uniqueKeyName(it))
            val text = texts.uniqueKey.withComment(it.comment)
            elements += createElement("$elementPath.uniqueKeyName", "string", text, fixedName)
        }

        if (column.precision > 0) {
            val precision = IntegerType(column.precision)
            elements += createElement("$elementPath.precision", "integer", texts.precision, precision)
        }

        if (column.scale != 0) {
            elements += createElement("$elementPath.scale", "integer", texts.scale, IntegerType(column.scale), min = 0)
        }

        context.foreignKeys.forEachIndexed { index, fk ->
            val fkPath = "$elementPath.fk${index + 1}"
            val targetSdName = fk.targetTable.toPascalCase()
            val fkTexts = ForeignKeyTexts(fk, targetSdName)
            // Target column *positionally* matching the local column (see ticket #10:
            // localColumns[i] <-> targetColumns[i], not the cartesian product of the two lists).
            val targetColumnName = fk.targetColumns[fk.localColumns.indexOf(column.name)].toCamelCase()

            elements += createElement(fkPath, "BackboneElement", fkTexts.foreignKey)
            elements +=
                createElement("$fkPath.reference", "Reference", fkTexts.reference).apply {
                    typeFirstRep.addTargetProfile(targetSdName)
                }
            val fixedTarget = StringType(targetColumnName)
            elements += createElement("$fkPath.targetColumn", "string", fkTexts.targetColumn, fixedTarget)
        }

        return elements
    }

    private fun buildPrimitiveElement(
        context: ColumnContext,
        elementPath: String,
        text: ElementText,
    ): ElementDefinition {
        val column = context.column
        return ElementDefinition().apply {
            id = elementPath
            path = elementPath
            min = context.min
            max = context.max
            addType(TypeRefComponent().apply { code = context.fhirType })
            text.applyTo(this)
            maxLength(context.fhirType, column.length)?.let { maxLengthElement = IntegerType(it) }
        }
    }

    private fun createElement(
        path: String,
        typeCode: String,
        text: ElementText,
        fixed: Type? = null,
        min: Int = 1,
    ): ElementDefinition =
        ElementDefinition().apply {
            id = path
            this.path = path
            this.min = min
            max = "1"
            addType(TypeRefComponent().apply { code = typeCode })
            text.applyTo(this)
            fixed?.let { this.fixed = it }
        }

    // ─────────────────────────────────────────────────────────────────────────

    private fun sqlTypeToFhirType(
        sqlType: String,
        dateIncludesTime: Boolean,
    ): String =
        when (sqlType.substringBefore("(").trim()) {
            "VARCHAR", "VARCHAR2", "NVARCHAR", "NVARCHAR2",
            "CHAR", "NCHAR", "CLOB", "NCLOB", "TEXT",
            "LONG", "XMLTYPE",
            -> "string"

            "BOOLEAN", "BOOL" -> "boolean"

            "INTEGER", "INT", "INT4", "SMALLINT",
            "TINYINT", "INT2",
            "BINARY_INTEGER", "PLS_INTEGER",
            "TINYINT UNSIGNED", "SMALLINT UNSIGNED",
            -> "integer"

            "NUMBER", "NUMERIC", "DECIMAL",
            "FLOAT", "REAL", "DOUBLE",
            "FLOAT8", "BINARY_FLOAT", "BINARY_DOUBLE",
            // FHIR R4 has no 64-bit integer.
            "BIGINT", "INT8",
            // Their values can exceed the 32 signed bits of an integer.
            "INT UNSIGNED", "INTEGER UNSIGNED", "BIGINT UNSIGNED",
            -> "decimal"

            "DATE" -> if (dateIncludesTime) "dateTime" else "date"
            "TIMESTAMP", "TIMESTAMP WITH TIME ZONE" -> "dateTime"
            "TIME", "INTERVAL" -> "string"

            "UUID", "GUID", "RAW" -> "uuid"
            "BLOB", "BYTEA", "BINARY",
            "VARBINARY", "LONGVARBINARY",
            -> "base64Binary"

            "JSON", "JSONB" -> "string"

            else -> "string"
        }

    // ─────────────────────────────────────────────────────────────────────────

    /** chk_note CHECK → chk-note-check  (valid FSH key) */
    private fun String.toConstraintKey() =
        lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
}

private const val BASE64_BYTES = 3
private const val BASE64_CHARACTERS = 4

/**
 * The maximum length of a [fhirType] in characters, for a column of [length]. A binary column counts bytes, and
 * base64 writes each group of 3 bytes, even incomplete, as 4 characters.
 */
private fun maxLength(
    fhirType: String,
    length: Int,
): Int? {
    val characters =
        when (fhirType) {
            "string" -> length.toLong()
            "base64Binary" -> (length + BASE64_BYTES - 1L) / BASE64_BYTES * BASE64_CHARACTERS
            else -> 0
        }
    return characters.takeIf { it in 1..Int.MAX_VALUE }?.toInt()
}

/**
 * Adds [key] to this set of keys already seen within the same table, or throws the exception
 * from [exception] if it's already there — a pattern shared by CHECK keys (#11) and UNIQUE
 * names (#15) within a table (see ticket #17; the sdId collision between tables, #14/#16, no
 * longer throws since the partial success added in #16, and so no longer follows this same shape).
 */
private fun MutableSet<String>.addOrThrow(
    key: String,
    exception: () -> MappingValidationException,
) {
    if (!add(key)) throw exception()
}

private fun logicalModel(
    tableName: String,
    comment: String?,
): StructureDefinition =
    StructureDefinition().apply {
        name = tableName.toPascalCase()
        url = "${StructureDefinitionMapper.BASE_URL}/$name"
        baseDefinition = "Base"
        id = tableName.toKebabCase()
        title = tableName
        status = PublicationStatus.DRAFT
        kind = StructureDefinitionKind.LOGICAL
        abstract = false
        type = name
        derivation = TypeDerivationRule.SPECIALIZATION
        description = comment
        addExtension(Extension(EXT_CHARACTERISTICS, CodeType("can-be-target")))
    }

/** The root element of a Logical Model. SUSHI builds its text from the model's Title and Description. */
private fun rootElement(sdName: String): ElementDefinition =
    ElementDefinition().apply {
        id = sdName
        path = sdName
        min = 0
        max = "*"
        addType(TypeRefComponent().apply { code = "Base" })
    }

/** Use the declared UNIQUE name or derive one from its columns (e.g. code -> uq-code). */
private fun uniqueKeyName(uniqueKey: SqlUniqueKey): String =
    uniqueKey.name
        ?: "uq-" + uniqueKey.columns.joinToString("-") { it.toKebabCase() }

/** A Stub Logical Model under construction: its referenced columns with the FHIR type of their first local column. */
private class StubTarget(
    val table: String,
) {
    data class Column(
        val name: String,
        val type: String,
    )

    val columns = linkedMapOf<String, Column>()
    private val warned = mutableSetOf<String>()

    fun addColumns(
        source: SqlTable,
        fk: SqlForeignKey,
        fhirType: (SqlColumn) -> String,
    ) {
        val sourceColumns = source.columns.associateBy { it.name }
        for ((local, target) in fk.localColumns.zip(fk.targetColumns)) {
            val column = sourceColumns[local] ?: continue
            val camel = target.toCamelCase()
            val type = fhirType(column)
            val firstLocalType = columns.putIfAbsent(camel, Column(target, type))?.type
            if (firstLocalType != null && firstLocalType != type && warned.add(camel)) {
                log.warn("Conflicting types for $table.$target: keeping $firstLocalType, ignoring $type")
            }
        }
    }
}
