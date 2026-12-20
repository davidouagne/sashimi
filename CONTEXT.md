# Sashimi — Domain Glossary

Sashimi translates a **SQL Table** (a `CREATE TABLE` in a DDL file) into a FHIR **Logical Model**, expressed as a **StructureDefinition** with one **ElementDefinition** per SQL Column.

## Product scope

- **Data Knowledge**: what a DDL says about the stored data: schemas, tables, columns with their types and nullability, comments, relations and constraints. It is the only thing Sashimi transcribes.
  _Avoid_: metadata, schema information
- **Physical Detail**: what a DDL says about storage or operations rather than about the data: tablespaces, storage parameters, logging, partitions, non-unique indexes, constraint states, grants. Sashimi discards it without treating it as a loss.
  _Avoid_: IT information, physical clause
- **Knowledge Loss**: a piece of Data Knowledge present in the DDL that Sashimi cannot carry into a Logical Model, such as a virtual column's expression or a type's byte/char semantics. Each one is reported.
- **Dialect Normalization**: the rewriting of a DDL into standard SQL that keeps only Data Knowledge, so that a dialect the parser does not support can still be transcribed.
  _Avoid_: preprocessing, cleaning

## SQL-side vocabulary

- **Schema**: the namespace that qualifies a SQL Table. Optional: an unqualified table has no Schema.
- **SQL dialect** is the source database dialect selected with `--dialect`. Sashimi uses the same jOOQ parse dialect (`DEFAULT`) for `ORACLE` and `DEFAULT`. For `ORACLE`, it also records on each SQL Table that `DATE` includes a time.
- **SQL Table**: identified by its optional Schema and its name; holds SQL Columns and constraints declared by `CREATE TABLE`. Later `ALTER TABLE … ADD` statements can add a Primary Key, Foreign Keys, Unique Keys and Check Constraints in file order. A table may carry a comment (`COMMENT ON TABLE`).
- **SQL Column**: one column of a SQL Table — a name, a SQL type (with optional length/precision/scale), a nullability, and an optional column-level comment (`COMMENT ON COLUMN`).
- **Primary Key**: the set of SQL Column names that uniquely identify a row in a SQL Table.
- **Foreign Key**: a set of local SQL Column names referencing a set of SQL Column names on a target SQL Table.
- **Unique Key**: a named set of SQL Column names constrained to unique values, declared as a `UNIQUE` constraint or as a unique index.
- **Check Constraint**: a named or anonymous boolean condition attached to a SQL Table. A Check Constraint of the form `column IS NOT NULL` also forces that column's cardinality (see Not-Null-Forcing Column below), on top of being rendered as an Invariant.
- **Not-Null-Forcing Column**: a SQL Column made non-nullable by a Check Constraint even though its own DDL nullability clause allows NULL. Distinct from the SQL Column's own nullability, which is a separate DDL fact.

## FHIR-side vocabulary

- **Logical Model**: the FHIR StructureDefinition produced for one SQL Table (`kind = logical`, `derivation = specialization`).
- **Stub Logical Model**: a minimal Logical Model for a foreign key target table missing from the input DDL. It contains only the referenced columns, in first-reference order. Each takes its FHIR type from the first corresponding local column.
- **Invariant**: an `ElementDefinition.constraint` on the Logical Model's root element. It documents, with severity `#warning` and no executable expression, either an original SQL CHECK condition or a uniqueness declared on an expression rather than on SQL Columns (a unique index on `UPPER(name)`). A comment on the constraint enriches its text. See [ADR-0005](docs/adr/0005-document-check-invariants.md).
- **Backbone Element**: an ElementDefinition whose FHIR type is `BackboneElement` rather than a primitive/complex FHIR type, itself carrying nested child ElementDefinitions. Wraps a SQL Column's own element whenever that column carries at least one structural fact (Primary Key membership, Foreign Key participation, Unique Key membership, numeric precision) — replaced the extension-based representation used before [wayfinder map #18](https://github.com/davidouagne/sashimi/issues/18) (see `docs/adr/0001-backbone-element-over-extensions-for-column-facts.md` and `docs/backbone-element-migration-spec.md`).

## Mapping rules (SQL → FHIR)

| SQL-side                              | FHIR-side                                            |
|----------------------------------------|-------------------------------------------------------|
| SQL Table                              | Logical Model (StructureDefinition)                    |
| SQL Column                             | ElementDefinition (Backbone Element if it carries ≥1 structural fact below, else unwrapped) |
| SQL Column of type `DATE`               | `dateTime` for Oracle, `date` for all other dialects |
| SQL Column NOT NULL, or Not-Null-Forcing Column | ElementDefinition.min = 1                     |
| SQL Column's own value, on a wrapped column | Backbone Element child `.value` — omitted for a Foreign Key column, whose `.fkN.reference` already carries the value |
| Primary Key member                     | Backbone Element child `.isPrimaryKey: boolean` (present only if true) |
| Foreign Key                            | Backbone Element child group `.fkN.reference: Reference(target Logical Model)` + `.fkN.targetColumn: string`, one group per distinct Foreign Key, always indexed from `fk1` even for a single FK |
| Unique Key member                      | Backbone Element child `.uniqueKeyName: string` (the resolved constraint name) |
| Numeric precision / scale              | Backbone Element children `.precision: integer` / `.scale: integer` |
| Check Constraint                       | Invariant on the Logical Model's root element            |

**Element texts.** Every generated column and Backbone Element child has a one-line `short` and an explicit FSH `^definition`. A column comment documents the column itself, including a Backbone Element wrapper. Its definition keeps line breaks. Without a comment, the text uses the SQL column and table names. Backbone Element children describe their own role. The root keeps the model's Title and Description.

## Notes

- The SQL-side vocabulary (SQL Table, SQL Column, Primary/Foreign/Unique Key, Check Constraint, Not-Null-Forcing Column) is the seam between `SqlTableParser` and `StructureDefinitionMapper` (see [wayfinder map #1](https://github.com/davidouagne/sashimi/issues/1), ticket #3): `SqlTableParser.parse()` returns fully-resolved SQL Tables — comments, keys, and checks already attached — so `StructureDefinitionMapper` never depends on jOOQ's internal QOM types.
- **Every Backbone Element child that represents a schema-constant fact — `.isPrimaryKey`, `.uniqueKeyName`, `.precision`, `.scale`, `.fkN.targetColumn` — is fixed to its resolved value**, the same way the extension-based form fixed its `value[x]`: `StructureDefinitionMapper` sets `ElementDefinition.fixed`, and `FshWriter` renders it as an FSH Assignment Rule (`* wertid.isPrimaryKey = true`, `* code.uniqueKeyName = "uq-code"`, `* zugId.fk1.targetColumn = "zugId"`). Only `.value` (the column's own scalar) and `.fkN.reference` (the actual target instance a row references) are declared with no fixed value — those genuinely vary per row. See `docs/adr/0001-backbone-element-over-extensions-for-column-facts.md`.
