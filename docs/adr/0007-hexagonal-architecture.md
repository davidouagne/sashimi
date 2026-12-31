# Hexagonal architecture enforced by ArchUnit

**Status:** accepted

The packages `parser`, `mapper` and `writer` already followed the pipeline, but nothing held the boundaries: the SQL model lived in the package that uses jOOQ, and the picocli command also orchestrated the run and wrote files. We adopt a hexagonal architecture and check it with ArchUnit, so that parsing and output can change without touching the SQL → FHIR mapping.

## Structure

| Package | Role | Content |
| --- | --- | --- |
| `domain.sql` | Domain | SQL Table, its constraints, neutral CHECK conditions |
| `domain.mapping` | Domain | Mapping of SQL Tables to Logical Models |
| `application` | Use case and driven ports | `TranscribeDdl`, `DdlParser`, `LogicalModelStore` |
| `adapter.cli` | Driving adapter | Quarkus entry point, picocli commands, exit code |
| `adapter.jooq` | Driven adapter | DDL parsing with jOOQ, implements `DdlParser` |
| `adapter.fsh` | Driven adapter | FSH rendering and files, implements `LogicalModelStore` |

Only the driven side has interfaces. The CLI calls `TranscribeDdl` directly, because an interface with a single implementation would add nothing. For the same reason, the use case creates the stateless mapper itself.

## Rules

`ArchitectureTest` runs with `./gradlew test`, so the required `CI status` check covers it:

- Dependencies point inwards, and adapters do not depend on each other.
- Every production class belongs to one of the packages above.
- The domain may use only the Java and Kotlin standard libraries without I/O, SLF4J and `org.hl7.fhir.r4.model`. The application may also use the domain and CDI annotations. This is a whitelist, so a new library is rejected until someone allows it here.
- Only `adapter.jooq` uses jOOQ, and only `adapter.cli` uses picocli.

There is no baseline of tolerated violations. Changing a rule means updating this ADR.

## Considered options

- **Our own Logical Model type instead of HAPI's `StructureDefinition` in the domain.** Rejected: a Logical Model is by definition a FHIR StructureDefinition, and producing one is the purpose of the tool. The mapper, the writer and their tests would need rewriting for little gain. The exception covers the R4 model package only, not `ca.uhn.hapi`.
- **One Gradle module per layer.** Rejected: the compiler would enforce the boundaries, but the build overhead is too high for a code base this small.

## Consequences

- ArchUnit reads bytecode. It cannot see the use of a Kotlin `const val`, which the compiler inlines, so review must catch a constant taken from the wrong layer.
- Log lines carry the class name as their category, so this change renames the categories users see.
