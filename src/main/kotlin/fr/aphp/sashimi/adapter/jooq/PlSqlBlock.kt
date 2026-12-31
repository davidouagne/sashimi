package fr.aphp.sashimi.adapter.jooq

private val routines = setOf("FUNCTION", "PROCEDURE", "PACKAGE", "BODY")
private val bodyStarts = setOf("BEGIN", "DECLARE", "COMPOUND")

/** Statements that cannot appear inside a PL/SQL body, so they end it even without a `/` line. */
private val blockEnders = setOf("CREATE", "ALTER", "COMMENT", "GRANT", "REVOKE")

/** True when a PL/SQL body follows, whose semicolons do not end the statement. */
internal fun List<MatchResult>.opensBlock(): Boolean =
    when (word(0)) {
        "DECLARE" -> true
        "BEGIN" -> size > 1 && word(1) !in setOf("TRANSACTION", "WORK")
        "CREATE" -> createdObjectIndex()?.let { opensRoutine(it) } == true
        else -> false
    }

private fun List<MatchResult>.opensRoutine(created: Int): Boolean =
    when (if (word(created + 1) == "BODY") "BODY" else word(created)) {
        "TRIGGER" -> indices.any { word(it) in bodyStarts }
        // PostgreSQL quotes the body instead: AS $$ … $$.
        in routines -> indices.any { word(it) in bodyStarts || word(it) in setOf("IS", "AS") && !isQuoted(it + 1) }
        else -> false
    }

internal fun List<MatchResult>.endsBlock(): Boolean {
    val isVariable = word(0) == "COMMENT" && word(1) != "ON"
    return word(0) in blockEnders && !isVariable
}

private fun List<MatchResult>.isQuoted(index: Int): Boolean = getOrNull(index)?.value?.first() in setOf('\'', '$')
