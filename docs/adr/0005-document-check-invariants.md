# Document SQL CHECK conditions until FHIRPath translation is available

**Status:** accepted (see [#116](https://github.com/davidouagne/sashimi/issues/116)); partly superseded by
[ADR-0006](0006-translate-check-invariants.md) for translatable checks

## Context

An expression of `true` passes every validation. Pairing it with error severity
suggested that a validator could enforce the database rule. Rendering SQL
through PostgreSQL also changed familiar functions such as Oracle's `trunc`
and `NVL`, making the original condition harder to recognise.

## Decision

For [#116](https://github.com/davidouagne/sashimi/issues/116), keep the root
invariant and its `obeys` rule as documentation. Use the text inside the CHECK
parentheses, collapsing whitespace between tokens and preserving quoted text.
Line comments are dropped: once line breaks collapse, a `--` comment would
otherwise appear to swallow the rest of the condition. Block comments stay.
A comment on the constraint comes first, followed by the condition as `(SQL: …)`.
Use warning severity and omit the expression until
[#147](https://github.com/davidouagne/sashimi/issues/147) introduces FHIRPath
translation. A CHECK that forces a column to be present still sets its minimum
cardinality to one.

## Consequences

Existing anonymous keys depend on the normalised PostgreSQL rendering.
Computing them from source would change references when SQL spelling or
formatting varies. Keep that rendering for key generation. An Oracle condition
that jOOQ cannot read has no rendering, so its key comes from the source text. If the parser
cannot associate a CHECK with its source safely, reuse the normalised text
as a fallback description and log the fallback at DEBUG level.

SUSHI 3.16.5 accepts these documentation-only invariants. Consumers must
continue to rely on the database for enforcement of the SQL condition.
