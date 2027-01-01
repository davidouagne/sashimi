---
status: accepted (since 2.0.0)
---

# Normalize DDL by whitelist before parsing with jOOQ DEFAULT

Sashimi transcribes only Data Knowledge (see `CONTEXT.md`). jOOQ's free edition has no Oracle parser, so an Oracle DDL is parsed with `SQLDialect.DEFAULT`. Until 1.x, Sashimi erased a fixed list of Oracle Physical Details before parsing. Any clause missing from that list, such as `STORAGE`, `PARTITION BY` or `LOB … STORE AS`, made jOOQ reject the whole statement. That lost the table's Data Knowledge.

Since 2.0.0, a Dialect Normalization step rewrites the DDL into standard SQL by keeping only what carries Data Knowledge. All other content is discarded:

- **Statements.** Only `CREATE TABLE`, `ALTER TABLE … ADD` of a column or constraint, `COMMENT ON` and `CREATE UNIQUE INDEX` are kept, in every dialect. `COMMENT ON` is read for tables, columns and constraints; a comment on a schema or an index is a Knowledge Loss. A unique index is rewritten as the `UNIQUE` constraint it amounts to, so its names resolve like those of any constraint; on an expression or with a `WHERE` condition, it is documented by an Invariant instead. An index whose uniqueness a key already implies adds nothing (see Unique Key in [`CONTEXT.md`](../../CONTEXT.md)).
- **Table definitions.** Everything after the column list of a `CREATE TABLE` is dropped. Each column or constraint keeps only its name, type, `NOT NULL`, `CONSTRAINT`, `PRIMARY KEY`, `UNIQUE`, `REFERENCES` and `CHECK`. A fact that a dropped clause implies is written in its place: `NOT NULL` for an identity or `DEFAULT ON NULL`, and a text type for a virtual column declared without one.
- **Oracle only.** Oracle types are rewritten to standard types with an explicit mapping. `CHECK` conditions are captured verbatim before jOOQ sees them, and a condition jOOQ cannot read by itself is replaced with a neutral one. An Oracle-only function can no longer make a table unparseable, and the conditions jOOQ reads are still translated (ADR-0006).
- **MySQL only.** Number types lose their display width and sign options, which jOOQ often rejects. Only a 32-bit integer keeps `UNSIGNED`, because it changes the FHIR type, and a 64-bit one becomes `NUMERIC(20)`, which has its precision. In every case, the fact that values are never negative is a Knowledge Loss.
- **Limits.** jOOQ gives a type the same precision in every dialect, and sometimes a wrong one. Sashimi corrects it from the documentation of each database. A limit in the model must accept every value of the column. A test checks each type of each dialect against that documentation.

Discarded Physical Details are summarized in one INFO line per file. Each Knowledge Loss is reported as a warning with its location and does not change the exit code. That covers what is dropped before parsing, including the `ALTER TABLE` actions other than an added column or constraint, and an addition that follows another action without a comma, and what cannot be attached afterwards: a comment that matches nothing, a key on an undeclared column, an ambiguous name. One loss has no location, because it appears only when mapping to FHIR: a column in several unique keys. While parsing, only a skipped statement that the whitelist keeps changes the exit code, to 1.

## Considered Options

- **Keep extending the blacklist.** Rejected: every new export option breaks parsing again, and the failure loses Data Knowledge rather than a Physical Detail.
- **Buy a commercial jOOQ edition for `SQLDialect.ORACLE`.** Rejected: it adds a licence cost and dependency for an open-source tool. It would also parse Physical Details that Sashimi then has to ignore.
- **Write an Oracle DDL grammar.** Rejected: much more work than the whitelist, for Physical Details Sashimi does not need.
