package fr.aphp.sashimi.adapter.jooq

/** What the Dialect Normalization does with a statement, read from its first keywords (ADR-0008). */
internal sealed interface StatementKind {
    /** Carries Data Knowledge that Sashimi reads. */
    data object Kept : StatementKind

    /** Adds nothing to report: its object is already reported as lost, or its name is part of the tables' names. */
    data object Covered : StatementKind

    /** Holds only Physical Details or behaviour: [label] names the statement, never its values. */
    data class Discarded(
        val label: String,
    ) : StatementKind

    /** Carries Data Knowledge that Sashimi cannot transcribe. [table] names the table it creates, if any. */
    data class Lost(
        val message: String,
        val table: String? = null,
    ) : StatementKind
}

/** Objects whose definition is Data Knowledge, although no Logical Model can carry it. */
private val knowledgeObjects = setOf("VIEW", "SEQUENCE", "TRIGGER", "TYPE", "DOMAIN")

/** Other schema objects. The first of these words names the created object, whatever its modifiers. */
private val otherObjects =
    setOf(
        "AGGREGATE",
        "CAST",
        "CLUSTER",
        "COLLATION",
        "CONTEXT",
        "CONVERSION",
        "DATABASE",
        "DIRECTORY",
        "EVENT",
        "EXTENSION",
        "FUNCTION",
        "INDEX",
        "JAVA",
        "LANGUAGE",
        "LIBRARY",
        "OPERATOR",
        "PACKAGE",
        "POLICY",
        "PROCEDURE",
        "PROFILE",
        "PUBLICATION",
        "ROLE",
        "RULE",
        "SCHEMA",
        "SERVER",
        "STATISTICS",
        "SUBSCRIPTION",
        "SYNONYM",
        "TABLESPACE",
        "USER",
    )
private val objects = knowledgeObjects + otherObjects

/** Objects that are not reported themselves, although a comment on them is Data Knowledge. */
private val commentedObjects = setOf("SCHEMA", "INDEX", "CONSTRAINT")

/** Actions of ALTER TABLE that change its Data Knowledge. Only added constraints are read so far. */
private val knowledgeActions = setOf("ADD", "ALTER", "CHANGE", "DROP", "MODIFY", "RENAME")

private val mysqlModifiers = setOf("IGNORE", "ONLINE", "OFFLINE")
internal val plainWord = Regex("[A-Za-z][A-Za-z0-9_]*")

internal fun List<MatchResult>.statementKind(): StatementKind =
    when (word(0)) {
        "CREATE" -> createKeywords()
        "COMMENT" -> commentKeywords()
        "ALTER" -> alterKeywords()
        else -> discarded(word(0))
    }

/** The label of an ALTER TABLE without any added constraint, or null if it drops Data Knowledge. */
internal fun List<MatchResult>.discardedAction(): StatementKind.Discarded? =
    if (word(0) in knowledgeActions) null else discarded("ALTER TABLE", word(0))

private fun List<MatchResult>.alterKeywords(): StatementKind =
    when {
        word(1) == "TABLE" || word(1) in mysqlModifiers && word(2) == "TABLE" -> StatementKind.Kept
        // A new enum value belongs to the type already reported.
        word(1) == "TYPE" && indices.any { word(it) == "ADD" } -> StatementKind.Covered
        else -> discarded("ALTER", word(1))
    }

private fun List<MatchResult>.createKeywords(): StatementKind {
    val table = createTableStart()
    return when {
        table != null && selectsRows(table) -> {
            val name = nameAt(table)
            StatementKind.Lost("TABLE ${name ?: UNNAMED} is not transcribed (CREATE TABLE AS SELECT)", table = name)
        }

        table != null -> StatementKind.Kept
        createsUniqueIndex() -> StatementKind.Kept
        else -> createdObject()
    }
}

private fun List<MatchResult>.createdObject(): StatementKind {
    val index = createdObjectIndex() ?: return discarded("CREATE")
    val kind = word(index)
    val next = word(index + 1)
    // CREATE TYPE BODY holds code, and CREATE MATERIALIZED VIEW LOG ON a refresh mechanism.
    val isPhysical = kind == "TYPE" && next == "BODY" || kind == "VIEW" && next == "LOG" && word(index + 2) == "ON"
    return when {
        kind == "SCHEMA" -> StatementKind.Covered
        kind !in knowledgeObjects || isPhysical -> discarded("CREATE", kind)
        word(index - 1) == "MATERIALIZED" -> lost("MATERIALIZED $kind", index + 1)
        else -> lost("$kind", index + 1)
    }
}

/** Index of the word that names the kind of object a CREATE statement creates. */
internal fun List<MatchResult>.createdObjectIndex(): Int? =
    indices.take(MAX_HEADER).firstOrNull { index ->
        // MySQL's DEFINER = user@host is an account, not an object.
        word(index) in objects && word(index - 1) !in accountSigns && word(index + 1) !in accountSigns
    }

private val accountSigns = setOf("=", "@")

/** Enough words for `CREATE ALGORITHM = … DEFINER = … @ … SQL SECURITY … VIEW`. */
private const val MAX_HEADER = 20

private fun List<MatchResult>.commentKeywords(): StatementKind {
    val index = if (word(2) == "MATERIALIZED") TARGET_AFTER_THREE_KEYWORDS else 2
    val kind = word(index)
    return when {
        word(1) != "ON" -> discarded("COMMENT")
        kind == "TABLE" || kind == "COLUMN" -> StatementKind.Kept
        // PostgreSQL also has COMMENT ON CONSTRAINT name ON DOMAIN domain.
        kind == "CONSTRAINT" && word(TARGET_AFTER_THREE_KEYWORDS + 2) != "DOMAIN" -> StatementKind.Kept
        kind in knowledgeObjects -> StatementKind.Covered
        kind in commentedObjects -> lost("COMMENT ON $kind", index + 1)
        else -> discarded("COMMENT ON", kind)
    }
}

private const val UNNAMED = "without a readable name"

private fun List<MatchResult>.lost(
    label: String,
    nameStart: Int,
) = StatementKind.Lost("$label ${nameAt(nameStart) ?: UNNAMED} is not transcribed")

/** The name at [start], after an optional `IF NOT EXISTS`, or null if it is not a standard identifier. */
private fun List<MatchResult>.nameAt(start: Int): String? {
    val name = skipTableModifiers(start, inAlter = false)
    return if (isName(name)) subList(name, nameEnd(name)).joinToString("") { it.value } else null
}

/** Labels a statement with its [keywords], leaving out anything that could be data. */
private fun discarded(vararg keywords: String?): StatementKind.Discarded {
    val label = keywords.filterNotNull().filter { it.split(' ').all(plainWord::matches) }.joinToString(" ")
    return StatementKind.Discarded(label.ifEmpty { "other" })
}
