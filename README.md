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
├── domain/
│   ├── sql/          # SQL model: SqlTable, SqlColumn, SqlForeignKey, CheckCondition…
│   └── mapping/      # SqlTable → HAPI StructureDefinition, CHECK → FHIRPath, naming
├── application/      # TranscribeDdl use case and its ports: DdlParser, LogicalModelStore
└── adapter/
    ├── cli/          # Quarkus entry point + Picocli commands (SashimiCommand, TranscribeCommand)
    ├── jooq/         # DdlParser: jOOQ DDL parser → List<SqlTable>
    └── fsh/          # LogicalModelStore: StructureDefinition → FSH files
```

Dependencies point towards `domain`, and ArchUnit checks them ([ADR-0007](docs/adr/0007-hexagonal-architecture.md)).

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
`DEFAULT` to uppercase. FSH element names still use camelCase
(e.g. `BEGINN` becomes `beginn`). The fixtures under
`src/test/resources/fixtures/` use `DEFAULT`, unless a `dialect.txt` names another.

`ORACLE` parses like `DEFAULT`, but gives types their Oracle meaning:

| Oracle type | Read as |
|---|---|
| `DATE` | FHIR `dateTime`, because it holds a time (`date` in the other dialects) |
| `RAW(n)`, `LONG RAW` | `VARBINARY(n)`, `BLOB` |
| `VARCHAR2(n BYTE)`, `VARCHAR2(n CHAR)` | the length `n`; the unit is a `Knowledge Loss` |
| `FLOAT(n)`, `INTERVAL DAY(n) TO SECOND(m)` | the type; its precision is a `Knowledge Loss` |
| `TIMESTAMP(n) WITH LOCAL TIME ZONE` | `TIMESTAMP(n) WITH TIME ZONE`; `LOCAL` is a `Knowledge Loss` |
| `XMLTYPE`, `SDO_GEOMETRY`, `LONG`, `BFILE`, `ROWID`, object types and any other | FHIR `string`; the type is a `Knowledge Loss` |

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
An unqualified foreign key target is first looked up in the schema of the
referencing table: in `S.C`, `REFERENCES T` targets `S.T` if the file declares it.
Otherwise, all three use the exact table name first. If one side omits the schema,
a unique match on the table name alone also works (`T` and `S.T`).
Different explicit schemas never match. An ALTER only sees the tables
declared before it: after `CREATE TABLE S.T`, `ALTER TABLE T` targets `S.T`
even if a later `CREATE TABLE T` is the exact match for comments and for foreign
keys of other schemas. Each use of an ambiguous name triggers a `Knowledge Loss`
warning listing the candidates.
Sashimi skips ambiguous ALTERs and comments and keeps ambiguous references
as written without generating a stub.
Foreign keys can reference tables outside the file. An ALTER with a missing or
premature target and a second primary key are each reported as a `Knowledge Loss`.
So is any other ALTER TABLE action that changes columns, constraints or names, such as
`ADD` or `MODIFY` on a column, `DROP` or `RENAME`: Sashimi does not apply it.
Actions on storage, partitions or constraint states are Physical Details.
An `ADD CONSTRAINT` that follows another action without a comma is a `Knowledge Loss` too.

CHECK invariants preserve the original condition in their description.
Sashimi emits a FHIRPath expression with `Severity: #error` when the entire
condition can be translated. Supported operations include null tests, comparisons,
`IN`, `BETWEEN` and Boolean combinations. A CHECK of the form `column IS NOT NULL`
also makes the column mandatory. Other checks remain documentation with
`Severity: #warning` and no expression. The INFO summary counts translations.
DEBUG logs explain each exclusion.
With `ORACLE`, a condition the parser cannot read, such as `REGEXP_COUNT(…) = 1`, is also kept
word for word instead of losing the table. See [the translation rules](docs/adr/0006-translate-check-invariants.md).

In every dialect, Sashimi reads only the statements that describe the stored data:
`CREATE TABLE`, constraints added by `ALTER TABLE`, `COMMENT ON` a table, column or
constraint, and `CREATE UNIQUE INDEX`. It drops the others:

- Views, sequences, triggers, user-defined types, `RENAME` and `CREATE TABLE … AS SELECT` hold
  knowledge that a Logical Model cannot carry. So do comments on schemas and
  indexes. Each one is reported as a `Knowledge Loss` warning with its line and column.
- Grants, plain indexes, functions, session settings, data and the like are ignored.

A statement ends at its `;`, or where the next one starts, so exports without
terminators and `SET` or `PROMPT` lines are accepted. If a dropped statement seems
to contain a `CREATE TABLE`, usually because of an unbalanced quote, a warning gives
its location.

In every dialect, a `CREATE TABLE` or an added constraint keeps only names, types,
`NOT NULL`, `CONSTRAINT`, `PRIMARY KEY`, `UNIQUE`, `REFERENCES` and `CHECK`:

- `DEFAULT` values, virtual column expressions, identity generation, MySQL inline comments
  and `KEY` shorthand for a primary key, `EXCLUDE` constraints, and columns taken from another
  table with `LIKE` or `INHERITS` are each reported as a `Knowledge Loss`. The virtual
  or identity column itself is kept, and an identity column stays mandatory. A virtual column
  declared without a type becomes text.
- Storage options, constraint states, `USING INDEX`, `ON DELETE`, inline indexes, everything
  after the column list (`TABLESPACE`, `PARTITION BY`, `LOB … STORE AS`…) and any clause
  Sashimi does not know are dropped.

Sashimi reports what it drops on two levels, and neither changes the exit code:

| Level | What | Message |
|---|---|---|
| `WARN` | Knowledge Loss | `Knowledge Loss at [line:column]: …`, one per occurrence, in file order |
| `INFO` | Physical Details | `Ignored Physical Details: …`, one per file, with the first keywords of each kind |

A unique index on columns becomes a unique key named after the index, unless a primary key or
another unique key already covers the same columns. A unique index on an expression, or with a
`WHERE` condition, becomes an invariant with `Severity: #warning` that documents it.
`uniqueKeyName` holds one name: when a column belongs to several unique keys, a `Knowledge Loss`
warning, without a location, lists the others.
The comment on a constraint is added to the text of its key element or invariant.

With `ORACLE` or `DEFAULT`, a line containing only `/` also ends a statement
outside comments and quoted values, as in SQL*Plus exports.

When one of the statements it reads fails to parse, Sashimi logs its location and the parser error,
skips that statement and continues. It writes the tables it could transcribe
and exits with code 1 if it skipped any statement. The exit code is also 1 if a table cannot
be mapped or written, or if the file gives no Logical Model at all.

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

## License

MIT — see [LICENSE.md](LICENSE.md). Developed by David Ouagne.
