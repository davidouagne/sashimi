# Sashimi

[![CI](https://github.com/davidouagne/sashimi/actions/workflows/ci.yml/badge.svg)](https://github.com/davidouagne/sashimi/actions/workflows/ci.yml)
[![License](https://img.shields.io/github/license/davidouagne/sashimi?cacheSeconds=3600)](LICENSE.md)
[![Latest release](https://img.shields.io/github/v/release/davidouagne/sashimi?include_prereleases)](https://github.com/davidouagne/sashimi/releases)
[![codecov](https://codecov.io/gh/davidouagne/sashimi/branch/main/graph/badge.svg)](https://codecov.io/gh/davidouagne/sashimi)

Kotlin/Quarkus CLI tool that parses a SQL DDL file and generates **FSH Logical Models** (FHIR Shorthand).

## Stack

| Layer        | Library                                     |
|--------------|---------------------------------------------|
| CLI / Runner | Quarkus (`QuarkusApplication` + Picocli)    |
| SQL parsing  | jOOQ `DSLContext.parser()`                  |
| FHIR model   | HAPI FHIR R4 `StructureDefinition`          |
| Output       | FSH (FHIR Shorthand), serialized manually   |

## Architecture

```
src/main/kotlin/fr/aphp/sashimi/
├── SashimiMain.kt                    # Quarkus entry point + Picocli commands (SashimiCommand, TranscribeCommand)
├── FhirExtensions.kt                 # Shared FHIR extension URLs (EXT_CHARACTERISTICS)
├── parser/
│   ├── SqlTable.kt                   # Domain model: SqlTable, SqlColumn, SqlForeignKey…
│   └── SqlTableParser.kt             # jOOQ DDL parser → List<SqlTable>
├── mapper/
│   ├── StructureDefinitionMapper.kt  # SqlTable → HAPI StructureDefinition
│   ├── InvariantText.kt              # CHECK rendering → anonymous keys, fallback text
│   └── NamingConventions.kt          # snake_case → PascalCase/camelCase/kebab-case
└── writer/
    └── FshWriter.kt                  # StructureDefinition → FSH text
```

The domain glossary (SQL Table, SQL Column, Logical Model, Invariant…) lives in `CONTEXT.md`.

## Build & Run

```bash
# Build
./gradlew build

# transcribe creates the output folder and any missing parent folders.
java -jar build/*-runner.jar transcribe \
  --input src/test/resources/fixtures/patient-record/input.sql \
  --output output
```

(the runner jar's name carries the version from `gradle.properties`, e.g. `sashimi-1.0.0-runner.jar` —
between releases, a local build reports the last released version; released jars are on the
[Releases page](https://github.com/davidouagne/sashimi/releases))

During parsing, `POSTGRES` folds unquoted identifiers to lowercase and
`DEFAULT` to uppercase. `ORACLE` parses like `DEFAULT` and changes only
the mapping of SQL `DATE` to FHIR `dateTime`, preserving the time of day.
The other dialects map `DATE` to `date`. FSH element names still use
camelCase (e.g. `BEGINN` becomes `beginn`). The fixtures under
`src/test/resources/fixtures/` use `DEFAULT`.

### Arguments (`transcribe` subcommand)

| Argument        | Required | Default                           | Description                                |
|------------------|-------------|-----------------------------------|---------------------------------------------|
| `-i`, `--input`  | ✅           | —                                  | SQL DDL file to transcribe (`CREATE TABLE`) |
| `-o`, `--output` | ❌           | the input file's folder           | **Folder** where the generated `.fsh` files are written (one per table). Created, with any missing parents, if it does not exist |
| `--dialect`      | ❌           | `DEFAULT`                          | SQL dialect: `POSTGRES`, `MYSQL`, `ORACLE`, `DEFAULT` |
| `--stub-missing-targets` | ❌ | — | Generate a minimal Logical Model for each foreign key target missing from the input. Existing files are never overwritten by a stub. |

One `StructureDefinition-<id>.fsh` file is written per table found in the DDL.

Sashimi applies `ALTER TABLE … ADD [CONSTRAINT name] …` for `PRIMARY KEY`,
`UNIQUE`, `FOREIGN KEY` and `CHECK` in file order, including grouped
`ADD (CONSTRAINT …, CONSTRAINT …)` and comma-separated `ADD …, ADD …`
actions. PostgreSQL exports can use `ALTER TABLE [IF EXISTS] [ONLY] name [*]`.
MySQL's `ADD CONSTRAINT` may omit the constraint name. A constraint name can
also be a keyword such as `primary`, except `check`, which jOOQ rejects.
`ALTER TABLE IF NOT EXISTS` is not valid SQL and is ignored.
ALTER requires a preceding `CREATE TABLE` in the same file, even with
`IF EXISTS`. Foreign keys and comments can also refer to later declarations.
All three use the exact table name first. If one side omits the schema,
a unique match on the table name alone also works (`T` and `S.T`).
Different explicit schemas never match. An ALTER only sees the tables
declared before it: after `CREATE TABLE S.T`, `ALTER TABLE T` targets `S.T`
even if a later `CREATE TABLE T` is the exact match for foreign keys and
comments. Ambiguous names trigger one warning listing the candidates.
Sashimi skips ambiguous ALTERs and comments and keeps ambiguous references
as written without generating a stub.
Foreign keys can reference tables outside the file. A missing or premature
target or a second primary key triggers a warning without changing the exit
code. Other ALTER actions are ignored without a diagnostic and do not
affect the exit code.

CHECK invariants preserve the original condition in their description.
Sashimi emits a FHIRPath expression with `Severity: #error` when the entire
condition can be translated. Supported operations include null tests, comparisons,
`IN`, `BETWEEN` and Boolean combinations. A CHECK of the form `column IS NOT NULL`
also makes the column mandatory. Other checks remain documentation with
`Severity: #warning` and no expression. The INFO summary counts translations.
DEBUG logs explain each exclusion. See [the translation rules](docs/adr/0006-translate-check-invariants.md).

For all dialects, Sashimi ignores Oracle constraint states (`ENABLE`, `DISABLE`,
`VALIDATE`, `NOVALIDATE`, `RELY`, `NORELY`), `TABLESPACE <name>`, `LOGGING`
and `NOLOGGING`. In constraints, the entire `USING INDEX` specification is
ignored, including index names, storage options and nested index definitions.

If parsing a `CREATE TABLE` or `CREATE [UNIQUE] INDEX` fails, Sashimi retries
once without **everything after the column list**. This can discard storage
options (`STORAGE`, `PCTFREE`, `SEGMENT CREATION`), compression, caching,
parallelism, LOB storage and partitioning, as well as other trailing syntax.
A successful retry keeps the statement. One warning per file lists ignored
clauses and the distinct first keywords of discarded table and index blocks.
Statements without a column list are never retried. If the retry fails,
Sashimi reports the original error.

With `ORACLE` or `DEFAULT`, a line containing only `/` also ends a statement
outside comments and quoted values, as in SQL*Plus exports.

When a statement fails to parse, Sashimi logs its location and the parser error,
skips that statement and continues. It writes the tables it could transcribe
and exits with code 1 if it skipped any statement.

## Example FSH output

From `src/test/resources/fixtures/patient-record/input.sql`:

```fsh
Logical: PatientRecord
Parent: Base
Id: patient-record
Title: "PATIENT_RECORD"
Characteristics: #can-be-target

* id 1..1 BackboneElement ""
* id.value 1..1 uuid ""
* id.isPrimaryKey 1..1 boolean "Primary key member"
* ipp 1..1 string ""
* ipp ^maxLength = 20
* lastName 1..1 string ""
* lastName ^maxLength = 255
* firstName 1..1 string ""
* firstName ^maxLength = 255
* birthDate 0..1 date ""
* gender 0..1 string ""
* gender ^maxLength = 10
* active 1..1 boolean ""
* createdAt 1..1 dateTime ""
* updatedAt 0..1 dateTime ""
```

## Tests

```bash
./gradlew test
```

`PipelineFixtureTest` runs the full pipeline on each case under
`src/test/resources/fixtures/<case>/` (`input.sql` + a reference
`expected.fsh`) and compares the produced FSH by strict equality. These
fixtures are also the project's reference examples — see
`src/test/resources/fixtures/patient-record/` for a simple case, or
`os-kern-fall/` / `os-mup-messungen/` for real-world schemas with foreign
keys and CHECK constraints.

An optional `cleaned.sql` supplies equivalent reference SQL, for example
with physical clauses removed or constraints declared inline.
Both SQL files must parse without skipped statements and produce identical
tables. Each additional table in such a fixture has an `expected-<id>.fsh`
reference file. See `oracle-dbms-metadata/`.

## Stability

As of `1.0.0`, the `transcribe` CLI's flags (`--input`, `--output`, `--dialect`) are
considered stable: a breaking change to any of them requires a major version bump.

The FSH generated for a given SQL DDL — the shape, naming, and structure of the produced
Logical Models — is **not yet** covered by that guarantee and may change in a minor or
patch release as the mapping continues to evolve.

## Next steps

- [ ] SUSHI integration to validate the generated FSH

## License

MIT — see [LICENSE.md](LICENSE.md). Developed by David Ouagne.
