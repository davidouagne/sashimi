package fr.aphp.sashimi.application

import org.hl7.fhir.r4.model.StructureDefinition

/** Driven port: publishes the generated Logical Models. */
interface LogicalModelStore {
    /**
     * Stores [models] then [stubs] under [target], created if missing. A model replaces
     * an existing one; a stub never does. A failure is reported and does not prevent the
     * others from being stored.
     *
     * @return false if anything could not be stored. A stub skipped because its target
     * already exists is not a failure.
     */
    fun store(
        models: List<StructureDefinition>,
        stubs: List<StructureDefinition>,
        target: String,
    ): Boolean
}
