package fr.aphp.sashimi.application

import fr.aphp.sashimi.domain.mapping.StructureDefinitionMapper
import jakarta.enterprise.context.ApplicationScoped
import org.slf4j.LoggerFactory

/** Use case: transcribes a DDL script into Logical Models and stores them. */
@ApplicationScoped
class TranscribeDdl(
    private val parser: DdlParser,
    private val store: LogicalModelStore,
) {
    private val log = LoggerFactory.getLogger(TranscribeDdl::class.java)
    private val mapper = StructureDefinitionMapper()

    /** [sourceName] only identifies the script in messages. */
    data class Request(
        val sql: String,
        val sourceName: String,
        val dialectName: String,
        val target: String,
        val stubMissingTargets: Boolean,
    )

    /** Returns true only if every statement was parsed, every table mapped and every model stored. */
    fun transcribe(request: Request): Boolean {
        val (tables, skippedStatements, skippedTables) = parser.parseWithDiagnostics(request.sql, request.dialectName)
        log.info("${tables.size} table(s) detected")

        val result = mapper.map(tables)
        result.failures.forEach { (tableName, exception) ->
            log.error("Table '$tableName' skipped: ${exception.message ?: exception.toString()}")
        }
        if (result.successes.isEmpty()) {
            log.error("No StructureDefinition generated from ${request.sourceName}")
            return false
        }

        val stubs = if (request.stubMissingTargets) mapper.mapMissingTargets(tables, skippedTables) else emptyList()
        val allStored = store.store(result.successes, stubs, request.target)
        return allStored && !skippedStatements && result.failures.isEmpty()
    }
}
