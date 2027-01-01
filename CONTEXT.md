# Sashimi — Domain Glossary

Sashimi translates a **SQL Table** (a `CREATE TABLE` in a DDL file) into a FHIR **Logical Model**, expressed as a **StructureDefinition** with one **ElementDefinition** per SQL Column.

## Product scope

- **Data Knowledge**: what a DDL says about the stored data: schemas, tables, columns with their types and nullability, comments, relations and constraints, and the objects that derive or generate its values, such as views, sequences and triggers. It is the only thing Sashimi transcribes.
  _Avoid_: metadata, schema information
- **Physical Detail**: what a DDL says about storage or operations rather than about the data: tablespaces, storage parameters, logging, partitions, non-unique indexes, constraint states, grants. Sashimi discards it without treating it as a loss, and lists the distinct kinds once per file.
  _Avoid_: IT information, physical clause
- **Knowledge Loss**: a piece of Data Knowledge present in the DDL that Sashimi cannot carry into a Logical Model, such as a virtual column's expression, a type's byte/char semantics, the `UNSIGNED` of a MySQL number, a column changed or dropped by `ALTER TABLE` or a key on an undeclared column. Each occurrence is reported with its line and column, except a column in several Unique Keys, which only the mapping to FHIR detects.
- **Dialect Normalization**: the rewriting of a DDL into standard SQL that keeps only Data Knowledge, so that a dialect the parser does not support can still be transcribed.
  _Avoid_: preprocessing, cleaning

## SQL-side vocabulary

- **Schema**: the namespace that qualifies a SQL Table. Optional: an unqualified table has no Schema.
- **SQL dialect** is the source database dialect selected with `--dialect`. Sashimi uses the same jOOQ parse dialect (`DEFAULT`) for `ORACLE` and `DEFAULT`. Each SQL Table records the dialect it was read in: for `ORACLE`, types keep their Oracle meaning (`DATE` includes a time, `RAW` is binary, a type without a standard equivalent is text) and an empty string literal is NULL; for `MYSQL`, `SERIAL` is a `BIGINT UNSIGNED`, `ZEROFILL` implies `UNSIGNED`, and string comparisons depend on collation, so CHECK constraints comparing strings stay documentary.
- **SQL Table**: identified by its optional Schema and its name; holds SQL Columns and constraints declared by `CREATE TABLE`. Foreign Keys, comments and ALTER statements name it through Table Name Resolution. Later `ALTER TABLE … ADD` statements can add SQL Columns, a Primary Key, Foreign Keys, Unique Keys and Check Constraints, in file order. Added columns come after the existing ones, and before the constraints of the same statement. A table may carry a comment (`COMMENT ON TABLE`). When several comments target the same table or column, the first one wins; a comment that matches nothing or repeats a target is a Knowledge Loss.
- **Table Name Resolution**: how a table name in a Foreign Key, an `ALTER TABLE … ADD`, a `CREATE UNIQUE INDEX` or a `COMMENT ON` finds its SQL Table. An unqualified Foreign Key target names the SQL Table of that name in the referencing table's Schema, if there is one. Otherwise an exact match wins. Otherwise, when one of the two names has no Schema, a unique SQL Table with the same last name part matches (`T` ↔ `S.T`); two explicit Schemas never match. Several matches make the name ambiguous, which is a Knowledge Loss wherever the name is used: the report lists the candidates, the name stays as written and no Stub Logical Model is built for it. An ALTER resolves against the SQL Tables declared before it in the file; Foreign Keys, unique indexes and comments resolve against the whole file.
- **SQL Column**: one column of a SQL Table — a name, a SQL type (with optional length/precision/scale), a nullability, and an optional column-level comment (`COMMENT ON COLUMN`).
- **Primary Key**: the set of SQL Column names that uniquely identify a row in a SQL Table. Its columns are mandatory, even without `NOT NULL`. If any local column is undeclared, the parser skips the entire key, which is a Knowledge Loss.
- **Foreign Key**: a set of local SQL Column names referencing a set of SQL Column names on a target SQL Table. If any local column is undeclared, the parser skips the entire key, which is a Knowledge Loss.
- **Unique Key**: a named set of SQL Column names constrained to unique values, declared as a `UNIQUE` constraint or as a unique index. An index adds nothing when its uniqueness is already implied: it is on the same columns as another Unique Key, or its columns include the whole Primary Key or a Unique Key whose columns are all mandatory. A column is mandatory when it is `NOT NULL`, belongs to the Primary Key or is a Not-Null-Forcing Column. A `UNIQUE` constraint is always kept. If any local column is undeclared, the parser skips the entire key, which is a Knowledge Loss.
- **Check Constraint**: a named or anonymous boolean condition attached to a SQL Table. A Check Constraint of the form `column IS NOT NULL` also forces that column's cardinality (see Not-Null-Forcing Column below), on top of being rendered as an Invariant.
- **Translatable Check Constraint**: a Check Constraint whose whole condition can be expressed in FHIRPath with SQL CHECK semantics under [ADR-0006](docs/adr/0006-translate-check-invariants.md).
- **Not-Null-Forcing Column**: a SQL Column made non-nullable by a Check Constraint even though its own DDL nullability clause allows NULL. Distinct from the SQL Column's own nullability, which is a separate DDL fact.

## FHIR-side vocabulary

- **Logical Model**: the FHIR StructureDefinition produced for one SQL Table (`kind = logical`, `derivation = specialization`).
- **Stub Logical Model**: a minimal Logical Model for a foreign key target table missing from the input DDL. It contains only the referenced columns, in first-reference order. Each takes its FHIR type from the first corresponding local column.
- **Invariant**: an `ElementDefinition.constraint` on the Logical Model's root element. It comes from a SQL CHECK condition, or from a uniqueness declared on an expression rather than on SQL Columns (a unique index on `UPPER(name)`) or limited to some rows (a unique index with a `WHERE` condition), unless a key already implies that uniqueness (see Unique Key). Its description preserves the original condition as specified by [ADR-0005](docs/adr/0005-document-check-invariants.md). A comment on the constraint enriches its text.
- **Enforced Invariant**: an Invariant with a FHIRPath expression translated from a Translatable Check Constraint and severity `#error`.
- **Documentary Invariant**: an Invariant with severity `#warning` that documents the source condition without an expression. A uniqueness declared on an expression, or limited to some rows, is always documentary.
- **Backbone Element**: an ElementDefinition whose FHIR type is `BackboneElement` rather than a primitive/complex FHIR type, itself carrying nested child ElementDefinitions. Wraps a SQL Column's own element whenever that column carries at least one structural fact (Primary Key membership, Foreign Key participation, Unique Key membership, numeric precision) — replaced the extension-based representation used before [wayfinder map #18](https://github.com/davidouagne/sashimi/issues/18) (see `docs/adr/0001-backbone-element-over-extensions-for-column-facts.md` and `docs/backbone-element-migration-spec.md`).

## Mapping rules (SQL → FHIR)

| SQL-side                              | FHIR-side                                            |
|----------------------------------------|-------------------------------------------------------|
| SQL Table                              | Logical Model (StructureDefinition)                    |
| Schema and name of the table           | Title as written (`OS_KERN.FALL`), Id in kebab case (`os-kern-fall`), name in Pascal case (`OsKernFall`) |
| Comment on the table                   | Description                                            |
| Foreign Key target missing from the DDL | Stub Logical Model, only with `--stub-missing-targets` |
| SQL Column                             | ElementDefinition (Backbone Element if it carries ≥1 structural fact below, else unwrapped) |
| Name of the column                     | Element name in camel case, from the lowercase words of the name (`START_DATE` → `startDate`, `"mixedCase"` → `mixedcase`) |
| Type of the column                     | FHIR type, see [SQL types](#sql-types)                 |
| Length of a text or binary column      | `maxLength` of the element, or of its `.value`, in characters: the length in base64 for a binary column, so 24 for `RAW(16)`. A Foreign Key column has no `.value`, so its length is not kept |
| Comment on the column                  | Text of the element, see [Element texts](#element-texts)           |
| SQL Column NOT NULL, identity or `SERIAL` column, Primary Key member, or Not-Null-Forcing Column | ElementDefinition.min = 1, otherwise 0 |
| SQL Column's own value, on a wrapped column | Backbone Element child `.value` — omitted for a Foreign Key column, whose `.fkN.reference` already carries the value |
| Primary Key member                     | Backbone Element child `.isPrimaryKey: boolean` (present only if true) |
| Foreign Key                            | Backbone Element child group `.fkN.reference: Reference(target Logical Model)` + `.fkN.targetColumn: string`, one group per distinct Foreign Key, always indexed from `fk1` even for a single FK |
| Unique Key member                      | Backbone Element child `.uniqueKeyName: string` (the resolved constraint name; the first one, with a Knowledge Loss, if the column belongs to several) |
| Uniqueness on an expression or on some rows | Documentary Invariant |
| Comment on a constraint | Added to the definition of `.isPrimaryKey`, `.uniqueKeyName` or `.fkN`, or to the Invariant's description |
| Numeric precision / scale              | Backbone Element children `.precision: integer` / `.scale: integer` (each present only if not 0). Integers get the default precision of their type, such as 10 for `INTEGER` (38 in Oracle), 7 for `MEDIUMINT`, 19 for `BIGINT` and 20 for `BIGINT UNSIGNED` or MySQL's `SERIAL`, and `TIMESTAMP(3)` has a precision of 3 |
| Check Constraint                       | Enforced Invariant if translatable, otherwise Documentary Invariant |

### SQL types

| SQL type | FHIR type |
|---|---|
| `VARCHAR`, `CHAR`, `CLOB`, `TEXT` and their variants | `string` |
| `BOOLEAN` | `boolean` |
| `INTEGER`, `SMALLINT`, `TINYINT`, and MySQL's `MEDIUMINT` | `integer`, but `decimal` for Oracle, which stores them as `NUMBER(38)` |
| `TINYINT`, `SMALLINT` or `MEDIUMINT` `UNSIGNED` | `integer` |
| `INTEGER` or `BIGINT` `UNSIGNED`, and MySQL's `SERIAL` | `decimal`, because their values can exceed the 32 signed bits of an `integer` |
| `NUMBER`, `NUMERIC`, `DECIMAL`, `FLOAT`, `REAL`, `DOUBLE` | `decimal`, even with a scale of 0 |
| `BIGINT` | `decimal`, because an `integer` holds only 32 bits in FHIR R4 |
| `DATE` | `dateTime` for Oracle, `date` for all other dialects |
| `TIMESTAMP`, `TIMESTAMP WITH TIME ZONE` (`TIMESTAMPTZ`) | `dateTime` |
| `UUID`, and `RAW(16)` outside Oracle | `uuid` |
| `BLOB`, `BINARY`, `VARBINARY`, `BYTEA`, and any other `RAW` | `base64Binary` |
| `TIME`, with or without a time zone, `INTERVAL`, `JSON` and any other type | `string` |

The expected FHIR type, precision, scale and maximum length of each SQL type are listed by dialect in [`src/test/resources/types`](src/test/resources/types), from the documentation of each database.

### Element texts

Every generated column and Backbone Element child has a one-line `short` and an explicit FSH `^definition`. A column comment documents the column itself, including a Backbone Element wrapper. Its definition keeps line breaks. Without a comment, the text uses the SQL column and table names. Backbone Element children describe their own role. The root keeps the model's Title and Description.

## Notes

- The SQL-side vocabulary (SQL Table, SQL Column, Primary/Foreign/Unique Key, Check Constraint, Not-Null-Forcing Column) belongs to the domain and is the seam between the `DdlParser` port and `StructureDefinitionMapper` (see [ADR-0007](docs/adr/0007-hexagonal-architecture.md) and [wayfinder map #1](https://github.com/davidouagne/sashimi/issues/1), ticket #3): its jOOQ implementation, `SqlTableParser`, returns fully-resolved SQL Tables — comments, keys, and checks already attached — so `StructureDefinitionMapper` never depends on jOOQ's internal QOM types.
- **Every Backbone Element child that represents a schema-constant fact — `.isPrimaryKey`, `.uniqueKeyName`, `.precision`, `.scale`, `.fkN.targetColumn` — is fixed to its resolved value**, the same way the extension-based form fixed its `value[x]`: `StructureDefinitionMapper` sets `ElementDefinition.fixed`, and `FshWriter` renders it as an FSH Assignment Rule (`* wertid.isPrimaryKey = true`, `* code.uniqueKeyName = "uq-code"`, `* zugId.fk1.targetColumn = "zugId"`). Only `.value` (the column's own scalar) and `.fkN.reference` (the actual target instance a row references) are declared with no fixed value — those genuinely vary per row. See `docs/adr/0001-backbone-element-over-extensions-for-column-facts.md`.
