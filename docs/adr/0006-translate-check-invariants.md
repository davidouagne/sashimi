# Translate simple SQL CHECK constraints into FHIRPath

**Status:** accepted (see [#147](https://github.com/davidouagne/sashimi/issues/147))

This decision partly supersedes [ADR-0005](0005-document-check-invariants.md):
translatable checks get an expression and error severity, and the others stay
documentary as ADR-0005 describes.

## Context

A SQL CHECK rejects a row only when the condition is false. A comparison with
a missing operand usually yields UNKNOWN. A FHIRPath comparison on an absent
element yields an empty collection. Validators need an explicit Boolean result.

## Decision

Translate the whole condition or keep it documentary. Enforcing a fragment
can reject valid rows, especially under OR or NOT. For a translated condition
`X`, emit `(X).empty() or (X)`. FHIRPath Boolean operators propagate empty
values using three-valued logic. Applying the guard once preserves combinations
such as FALSE AND UNKNOWN, which must fail. A standalone `col IS NOT NULL`
uses just `col.exists()` because it always returns a Boolean. Its minimum
cardinality remains one.

The parser converts jOOQ conditions to a neutral tree. The mapper resolves
column references against the same column metadata used to generate elements.
Paths start at the model root. A primitive uses `beginn`, for example, while
a wrapped column uses `fallId.value`. Foreign Key columns lack a scalar value
and the reference does not define one. Exclude them and unknown columns.

| SQL | FHIRPath before the outer guard |
| --- | --- |
| `IS NULL`, `IS NOT NULL` | `empty()`, `exists()` |
| `=`, `<>`, `!=`, `<`, `<=`, `>`, `>=` | The same comparisons with `<>` written as `!=` |
| `x IN (a, b)` | `x in (a \| b)` for literal lists |
| `x BETWEEN a AND b` | `(x >= a and x <= b)` |
| `NOT`, including `NOT IN` and `NOT BETWEEN` | `(X).not()` |
| `AND`, `OR` | Parenthesised operands joined by `and` or `or` |

Compare columns of the same FHIR type, treating integer and decimal
as one numeric family. A date and a dateTime are incompatible. Oracle DATE
uses the model's dateTime mapping. Allow numeric literals with numeric columns
and strings with string columns. Oracle treats an empty string as NULL, so
checks containing that literal stay documentary. Escape apostrophes and backslashes for
FHIRPath before the writer escapes the FSH string.

For CHAR(n) and NCHAR(n) with n greater than one, require every literal to
have exactly n characters. FHIRPath does not reproduce SQL blank padding.
MySQL string comparisons depend on collation, so exclude them even between
two columns. Null tests and numeric comparisons remain available. Exclude
functions, arithmetic, LIKE, CASE, subqueries, NULL and temporal literals.

## Consequences

Enforced Invariants carry an expression and error severity. Documentary
Invariants retain warning severity and omit the expression. Both preserve
the source description, invariant key and root `obeys` rule. Log the first
reason for each exclusion at DEBUG and the translation count at INFO.
HAPI parses and evaluates examples in tests only. Sashimi performs no
runtime validation of generated expressions.

Two dateTime values of different precision, such as `2020-01-01` and
`2020-01-01T10:00`, compare as empty in FHIRPath, so the guard lets them pass
where SQL would have compared them. Values from one export normally share a
precision; when they do not, the invariant can accept data the database would
reject, never the reverse.

`TIMESTAMP` and `TIMESTAMP WITH TIME ZONE` are both dateTime, so they compare.
SQL reads the value without a time zone in the session time zone, while a FHIR
dateTime with a time carries an offset that the export chooses. If the two
differ, the invariant can accept or reject a row where the database does the
opposite. Export these values with the offset of the database session.
