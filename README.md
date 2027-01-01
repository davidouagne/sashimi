# Sashimi

[![CI](https://github.com/davidouagne/sashimi/actions/workflows/ci.yml/badge.svg)](https://github.com/davidouagne/sashimi/actions/workflows/ci.yml)
[![License](https://img.shields.io/github/license/davidouagne/sashimi?cacheSeconds=3600)](LICENSE.md)
[![Latest release](https://img.shields.io/github/v/release/davidouagne/sashimi?include_prereleases)](https://github.com/davidouagne/sashimi/releases)
[![codecov](https://codecov.io/gh/davidouagne/sashimi/branch/main/graph/badge.svg)](https://codecov.io/gh/davidouagne/sashimi)

Kotlin/Quarkus CLI tool that parses a SQL DDL file and generates **FSH Logical Models** (FHIR Shorthand).

## Scope

Sashimi transcribes the **Data Knowledge** of a DDL, meaning what it says about the stored data, and nothing else:

| | Content | What Sashimi does |
|---|---|---|
| **Transcribed** | schemas, tables, columns (type, length, precision, scale, nullability), comments on tables, columns and constraints, primary, foreign and unique keys, unique indexes, CHECK constraints | Generates one Logical Model per table |
| **Knowledge Loss** | Data Knowledge that a Logical Model cannot carry: `DEFAULT` values, views, sequences, triggers, virtual column expressions, user-defined types… | Drops it and reports each occurrence |
| **Physical Detail** | storage and operations: tablespaces, partitions, non-unique indexes, constraint states, grants… | Drops it and lists the kinds once per file |

[What Sashimi reads](#what-sashimi-reads) gives the details, and [Reports and exit codes](#reports-and-exit-codes)
the messages. Sashimi does not generate a `sushi-config.yaml` or package an Implementation Guide.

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

### Arguments (`transcribe` subcommand)

| Argument        | Required | Default                           | Description                                |
|------------------|-------------|-----------------------------------|---------------------------------------------|
| `-i`, `--input`  | ✅           | —                                  | SQL DDL file to transcribe (`CREATE TABLE`) |
| `-o`, `--output` | ❌           | the input file's folder           | **Folder** where the generated `.fsh` files are written (one per table). Created, with any missing parents, if it does not exist |
| `--dialect`      | ❌           | `DEFAULT`                          | SQL dialect: `POSTGRES`, `MYSQL`, `ORACLE`, `DEFAULT` |
| `--stub-missing-targets` | ❌ | — | Generate a minimal Logical Model for each foreign key target missing from the input. Existing files are never overwritten by a stub. |

One `StructureDefinition-<id>.fsh` file is written per table found in the DDL.

## What Sashimi reads

A Dialect Normalization step first rewrites the DDL into standard SQL that keeps only its Data Knowledge, in every
dialect. A clause that Sashimi does not know is dropped, instead of making the whole table unreadable
([ADR-0008](docs/adr/0008-dialect-normalization-by-whitelist.md)). The mapping from SQL to FHIR is in
[`CONTEXT.md`](CONTEXT.md#mapping-rules-sql--fhir).

### Statements

In every dialect, Sashimi reads only the statements that describe the stored data:
`CREATE TABLE`, columns and constraints added by `ALTER TABLE`, `COMMENT ON` a table, column or
constraint, and `CREATE UNIQUE INDEX`. It drops the others:

- Views, sequences, triggers, user-defined types, `RENAME` and `CREATE TABLE … AS SELECT` hold
  knowledge that a Logical Model cannot carry. So do comments on schemas and
  indexes. Each one is reported as a `Knowledge Loss` warning with its line and column.
- Grants, plain indexes, functions, session settings, data and the like are ignored.

A statement ends at its `;`, or where the next one starts, so exports without
terminators and `SET` or `PROMPT` lines are accepted. If a dropped statement seems
to contain a `CREATE TABLE`, usually because of an unbalanced quote, a warning gives
its location.

With `ORACLE` or `DEFAULT`, a line containing only `/` also ends a statement
outside comments and quoted values, as in SQL*Plus exports.

### Table definitions

In every dialect, a `CREATE TABLE` and an added column or constraint keep only names, types,
`NOT NULL`, `CONSTRAINT`, `PRIMARY KEY`, `UNIQUE`, `REFERENCES` and `CHECK`:

- `DEFAULT` values, virtual column expressions, identity generation, MySQL inline comments
  and `KEY` shorthand for a primary key, `EXCLUDE` constraints, and columns taken from another
  table with `LIKE` or `INHERITS` are each reported as a `Knowledge Loss`. The virtual
  or identity column itself is kept, and an identity column stays mandatory. A virtual column
  declared without a type becomes text.
- The columns of a primary key are mandatory (`1..1`), even without `NOT NULL`.
- Storage options, constraint states, `USING INDEX`, `ON DELETE`, inline indexes, everything
  after the column list (`TABLESPACE`, `PARTITION BY`, `LOB … STORE AS`…) and any clause
  Sashimi does not know are dropped.

### Columns and constraints added by `ALTER TABLE`

Sashimi applies `ALTER TABLE … ADD [COLUMN] [IF NOT EXISTS] name type …` with the rules of a
`CREATE TABLE` column. Added columns come last, even with MySQL's `FIRST` or `AFTER`. A column that
the table already has keeps its first definition, and the second one is a `Knowledge Loss`, except
with `IF NOT EXISTS`.

It also applies `ALTER TABLE … ADD [CONSTRAINT name] …` for `PRIMARY KEY`,
`UNIQUE`, `FOREIGN KEY` and `CHECK` in file order, including grouped
`ADD (…, …)` and comma-separated `ADD …, ADD …` actions. Within one statement,
columns are added before constraints. PostgreSQL exports can use `ALTER TABLE [IF EXISTS] [ONLY] name [*]`.
MySQL's `ADD CONSTRAINT` may omit the constraint name. A constraint name can
also be a keyword such as `primary`, except `check`, which jOOQ rejects.
`ALTER TABLE IF NOT EXISTS` is not valid SQL: it is not applied, and is reported as a `Knowledge Loss`.
Foreign keys can reference tables outside the file. An ALTER with a missing or
premature target and a second primary key are each reported as a `Knowledge Loss`.
So is any other ALTER TABLE action that changes columns, constraints or names, such as
`MODIFY`, `DROP` or `RENAME`: Sashimi does not apply it.
Actions on storage, partitions or constraint states are Physical Details.
An `ADD` that follows another action without a comma is a `Knowledge Loss` too.

### Table names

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

### Unique indexes and constraint comments

A unique index on columns becomes a unique key named after the index, unless another unique key
already covers the same columns. A unique index on an expression, or with a
`WHERE` condition, becomes an invariant with `Severity: #warning` that documents it.
In both cases, an index adds nothing when its columns include the whole primary key, or a unique key
whose columns are all mandatory: it cannot reject a row that this key accepts. With a nullable column,
it can, so it is kept. `UNIQUE` constraints are always kept.
`uniqueKeyName` holds one name: when a column belongs to several unique keys, a `Knowledge Loss`
warning, without a location, lists the others.
The comment on a constraint is added to the text of its key element or invariant.

### CHECK constraints

CHECK invariants preserve the original condition in their description.
Sashimi emits a FHIRPath expression with `Severity: #error` when the entire
condition can be translated. Supported operations include null tests, comparisons,
`IN`, `BETWEEN` and Boolean combinations. A CHECK of the form `column IS NOT NULL`
also makes the column mandatory. Other checks remain documentation with
`Severity: #warning` and no expression. The INFO summary counts translations.
DEBUG logs explain each exclusion.
With `ORACLE`, a condition the parser cannot read, such as `REGEXP_COUNT(…) = 1`, is also kept
word for word instead of losing the table. See [the translation rules](docs/adr/0006-translate-check-invariants.md).

### Oracle

jOOQ's free edition has no Oracle parser, so the normalization also rewrites Oracle's own syntax.
`ORACLE` parses like `DEFAULT`, but gives types their Oracle meaning:

| Oracle type | Read as |
|---|---|
| `DATE` | FHIR `dateTime`, because it holds a time (`date` in the other dialects) |
| `INTEGER`, `INT`, `SMALLINT`, and `DECIMAL` or `NUMERIC` without a precision | `NUMBER(38)`, so FHIR `decimal` |
| `RAW(n)`, `LONG RAW` | `VARBINARY(n)`, `BLOB` |
| `VARCHAR2(n BYTE)`, `VARCHAR2(n CHAR)` | the length `n`; the unit is a `Knowledge Loss` |
| `FLOAT(n)`, `INTERVAL DAY(n) TO SECOND(m)` | the type; its precision is a `Knowledge Loss` |
| `TIMESTAMP(n) WITH LOCAL TIME ZONE` | `TIMESTAMP(n) WITH TIME ZONE`; `LOCAL` is a `Knowledge Loss` |
| `XMLTYPE`, `SDO_GEOMETRY`, `LONG`, `BFILE`, `ROWID`, object types and any other | FHIR `string`; the type is a `Knowledge Loss` |

### MySQL

jOOQ rejects some number types of MySQL. With `MYSQL`, Sashimi reads them as follows:

| MySQL type | Read as |
|---|---|
| `TINYINT`, `SMALLINT`, `MEDIUMINT` `UNSIGNED` | FHIR `integer`; `UNSIGNED` is a `Knowledge Loss` |
| `INT`, `BIGINT` `UNSIGNED` | FHIR `decimal`, because an R4 `integer` holds only 32 signed bits; `UNSIGNED` is a `Knowledge Loss` |
| `DECIMAL`, `FLOAT`, `DOUBLE` `UNSIGNED` | the type; `UNSIGNED` is a `Knowledge Loss` |
| `ZEROFILL` | `UNSIGNED`, which it implies |
| `SIGNED`, a display width such as `INT8(20)` | the type, without a loss |
| `INT1`, `INT3`, `MIDDLEINT`, `FLOAT4`, `FIXED` | `TINYINT`, `MEDIUMINT`, `MEDIUMINT`, `FLOAT`, `DECIMAL` |
| `ENUM`, `SET` | FHIR `string`; the allowed values are a `Knowledge Loss` |
| `SERIAL` | `BIGINT UNSIGNED NOT NULL UNIQUE`; its identity and `UNSIGNED` are a `Knowledge Loss` |

### Limits of the types

The precision and maximum length in the FSH come from the documentation of each database, and accept every
value of the column. [`src/test/resources/types`](src/test/resources/types) lists them for each dialect, so
choose the `--dialect` of your database: an `INTEGER` has 10 digits in most of them, but 38 in Oracle. A
binary length is given in base64 characters. In every dialect, `GEOMETRY` and `GEOGRAPHY` become FHIR `string`
with a `Knowledge Loss`.

## Reports and exit codes

Sashimi reports what it drops on two levels. Neither changes the exit code:

| Level | What | Message |
|---|---|---|
| `WARN` | Knowledge Loss | `Knowledge Loss at [line:column]: …`, one per occurrence, in file order |
| `INFO` | Physical Details | `Ignored Physical Details: …`, one per file, with the first keywords of each kind |

| Exit code | When |
|---|---|
| `0` | Every statement that Sashimi reads was parsed, and every table was written, even with losses |
| `1` | A statement that Sashimi reads could not be parsed, a table could not be mapped or written, the file gives no Logical Model at all, or the input file does not exist |
| `2` | The command line is not valid, for example without `--input` or with an unknown flag |

A statement that cannot be parsed is logged as an `ERROR` with its location and the parser error. Sashimi skips it,
continues, and writes the tables it could transcribe. An unknown `--dialect` only logs a warning and is read as `DEFAULT`.

## Example FSH output

Start of the model generated from `src/test/resources/fixtures/patient-record/input.sql`
(the whole file is `expected.fsh`, next to it):

```fsh
Logical: PatientRecord
Parent: Base
Id: patient-record
Title: "PATIENT_RECORD"
Characteristics: #can-be-target

* id 1..1 BackboneElement "Column ID of table PATIENT_RECORD"
* id ^definition = "Column ID of table PATIENT_RECORD."
* id.value 1..1 uuid "Value of column ID"
* id.value ^definition = "Value of column ID."
* id.isPrimaryKey 1..1 boolean "Primary key member"
* id.isPrimaryKey = true
* id.isPrimaryKey ^definition = "True: column ID is a member of the primary key."
* ipp 1..1 string "Identifiant permanent du patient (IPP). Attribué par l'établissement, au format \"8 chiffres\"."
* ipp ^maxLength = 20
* ipp ^definition = "Identifiant permanent du patient (IPP).\nAttribué par l'établissement, au format \"8 chiffres\"."
* lastName 1..1 string "Column LAST_NAME of table PATIENT_RECORD"
* lastName ^maxLength = 255
* lastName ^definition = "Column LAST_NAME of table PATIENT_RECORD."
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

### SUSHI check

The fixtures catch any change in the FSH, but not FSH that does not compile. CI therefore transcribes every
fixture with `--stub-missing-targets` and compiles the result with the latest
[SUSHI](https://github.com/FHIR/sushi), for FHIR R4 (4.0.1). Any SUSHI error fails the build. The same check
runs every week, to catch a breaking SUSHI release early ([ADR-0003](docs/adr/0003-ci-cd-chain.md)).
To run it locally, with Python and Node installed:

```bash
./gradlew quarkusBuild
python scripts/check-fsh.py build/sashimi-<version>-runner.jar
```

## Stability

Sashimi follows [semantic versioning](https://semver.org). A breaking change to one of these requires a major version:

- since `1.0.0`, the `transcribe` CLI's flags `--input`, `--output` and `--dialect`;
- since `2.0.0`, the **shape of the generated FSH** for the same DDL and the same flags:
  - the name, Id, Title, parent, characteristics and file name of each Logical Model;
  - the name, type, cardinality, maximum length and fixed value of its elements;
  - the key, severity and expression of its invariants.

A minor or patch release may still:

- add elements or invariants that leave the existing ones unchanged, for example to transcribe what was a Knowledge Loss;
- reword descriptions, such as `short` and `^definition`;
- fix FSH that SUSHI rejects for FHIR R4, the version that Sashimi targets;
- correct a model that misstates the DDL, for example a key that the DDL does not imply. The changelog
  then says which models to regenerate.

## License

MIT — see [LICENSE.md](LICENSE.md). Developed by David Ouagne.
