# Spec: extensions → BackboneElement for kind=logical StructureDefinitions

Consolidated deliverable of [wayfinder map #18](https://github.com/davidouagne/sashimi/issues/18). `StructureDefinitionMapper.kt` implements the rule below; the "Before" sections describe the extension-based form it replaced. All six golden fixtures were regenerated to the "After" shape described here, and `CONTEXT.md` was updated to match.

## Decisions consolidated

- [#19](https://github.com/davidouagne/sashimi/issues/19): confirmed FSH/SUSHI syntax — `BackboneElement` must be declared explicitly, named sibling sub-groups (not slicing) are the only valid mechanism for multiple FKs per column on a `kind = logical` StructureDefinition.
- [#20](https://github.com/davidouagne/sashimi/issues/20): PK/UNIQUE/precision children, and the `.value` child every wrapped column needs for its own SQL value.
- [#21](https://github.com/davidouagne/sashimi/issues/21): FK sub-groups (`.fkN.reference` / `.fkN.targetColumn`), and the rule that an FK column has *no* `.value` child (the reference already carries the value).

## General mapping rule

A column becomes a `BackboneElement`-typed wrapper **if and only if** it carries at least one of: Primary Key membership, Foreign Key participation, Unique Key membership, numeric precision. A column with none of these stays an unwrapped primitive element, exactly as today.

When wrapped, the children present are the union of whichever facts apply — every fact is an independent sibling under the same wrapper, **except** `.value`, which is mutually exclusive with any Foreign Key fact:

| Fact | Child | Type | Present when |
|---|---|---|---|
| The column's own SQL value | `.value` | original FHIR primitive type | Always, **unless** the column has ≥1 Foreign Key (the `.fkN.reference`(s) already carry the value) |
| Primary Key member | `.isPrimaryKey` | `boolean` | Only if true |
| Unique Key member | `.uniqueKeyName` | `string` (resolved name, e.g. `uq-code`, no `[UNIQUE]` suffix) | Only if member of a UNIQUE constraint |
| Numeric precision | `.precision` | `integer` | Only if `precision > 0` |
| Numeric scale | `.scale` | `integer` | Only if `scale > 0` |
| Foreign Key *N* | `.fkN.reference` + `.fkN.targetColumn` | `Reference(Target)` + `string` | Once per distinct FK the column participates in, always indexed from `fk1` |

The wrapper's own cardinality is the column's original min/max; `.value`, when present, inherits that same min/max (see `code`/`stornoDatum`/`relativefallnr` below — all `0..1` wrapper *and* `0..1` `.value`); `.isPrimaryKey`/`.uniqueKeyName`/`.precision`/`.fkN.*` are always `1..1` when present, `.scale` is `0..1` when present. `^maxLength` stays on `.value` when present. The wrapper carries the column comment, including on foreign keys. Every column and child has a one-line short and an explicit `^definition`. The definition preserves comment line breaks. Composite foreign keys list local columns in key order.

Every child above **except `.value` and `.fkN.reference`** carries a fixed value, via an FSH Assignment Rule right after its declaration — the same pinning role the extension's `value[x]` used to play: `.isPrimaryKey = true` (always true when present), `.uniqueKeyName = "<resolved name>"`, `.precision = <the actual integer>`, `.scale = <the actual integer>`, `.fkN.targetColumn = "<the resolved target column>"`. `.value` and `.fkN.reference` are the two facts that genuinely vary per row (the column's own scalar, and which target instance a given row references) — those stay declared with no fixed value.

No composition case is special-cased beyond this table — a column with PK + UNIQUE + precision (see `fallid` below) gets all three fact children as siblings, exactly like a column with only one fact would get just that one.

## Per-fixture expected shape

### `anonymous-constraints` — full before/after (from #20's resolution)

Covers: PK-only (`id`), UNIQUE-only (`code`), precision+UNIQUE (`a`, `b`). See [#20's resolution comment](https://github.com/davidouagne/sashimi/issues/20#issuecomment-5385821452) for the complete before/after FSH.

### `facility` — full before/after (from #21's resolution)

Covers: PK-only (`id`), single-FK-per-column within a composite constraint (`countryCode`, `regionCode` → `region`), multi-FK-on-one-column (`responsibleId` → `person` or `organization`). See [#21's resolution comment](https://github.com/davidouagne/sashimi/issues/21#issuecomment-5385836469) for the complete before/after FSH.

### `encounter` / `patient-record` — full after

Both fixtures render a different table (`encounter`, `patient_record`) from the same shared `input.sql`; neither table declares any Foreign Key. Only each table's own PK column is wrapped; every other column is untouched.

`encounter`, after:

```fsh
* id 1..1 BackboneElement "Column ID of table ENCOUNTER"
* id ^definition = "Column ID of table ENCOUNTER."
* id.value 1..1 uuid "Value of column ID"
* id.value ^definition = "Value of column ID."
* id.isPrimaryKey 1..1 boolean "Primary key member"
* id.isPrimaryKey = true
* id.isPrimaryKey ^definition = "True: column ID is a member of the primary key."
* patientId 1..1 uuid "Column PATIENT_ID of table ENCOUNTER"
* patientId ^definition = "Column PATIENT_ID of table ENCOUNTER."
* encounterDate 1..1 dateTime "Column ENCOUNTER_DATE of table ENCOUNTER"
* encounterDate ^definition = "Column ENCOUNTER_DATE of table ENCOUNTER."
* dischargeDate 0..1 dateTime "Column DISCHARGE_DATE of table ENCOUNTER"
* dischargeDate ^definition = "Column DISCHARGE_DATE of table ENCOUNTER."
* status 1..1 string "Column STATUS of table ENCOUNTER"
* status ^maxLength = 50
* status ^definition = "Column STATUS of table ENCOUNTER."
* note 0..1 string "Column NOTE of table ENCOUNTER"
* note ^definition = "Column NOTE of table ENCOUNTER."
```

`patient-record`, after:

```fsh
* id 1..1 BackboneElement "Column ID of table PATIENT_RECORD"
* id ^definition = "Column ID of table PATIENT_RECORD."
* id.value 1..1 uuid "Value of column ID"
* id.value ^definition = "Value of column ID."
* id.isPrimaryKey 1..1 boolean "Primary key member"
* id.isPrimaryKey = true
* id.isPrimaryKey ^definition = "True: column ID is a member of the primary key."
* ipp 1..1 string "Column IPP of table PATIENT_RECORD"
* ipp ^maxLength = 20
* ipp ^definition = "Column IPP of table PATIENT_RECORD."
* lastName 1..1 string "Column LAST_NAME of table PATIENT_RECORD"
* lastName ^maxLength = 255
* lastName ^definition = "Column LAST_NAME of table PATIENT_RECORD."
* firstName 1..1 string "Column FIRST_NAME of table PATIENT_RECORD"
* firstName ^maxLength = 255
* firstName ^definition = "Column FIRST_NAME of table PATIENT_RECORD."
* birthDate 0..1 date "Column BIRTH_DATE of table PATIENT_RECORD"
* birthDate ^definition = "Column BIRTH_DATE of table PATIENT_RECORD."
* gender 0..1 string "Column GENDER of table PATIENT_RECORD"
* gender ^maxLength = 10
* gender ^definition = "Column GENDER of table PATIENT_RECORD."
* active 1..1 boolean "Column ACTIVE of table PATIENT_RECORD"
* active ^definition = "Column ACTIVE of table PATIENT_RECORD."
* createdAt 1..1 dateTime "Column CREATED_AT of table PATIENT_RECORD"
* createdAt ^definition = "Column CREATED_AT of table PATIENT_RECORD."
* updatedAt 0..1 dateTime "Column UPDATED_AT of table PATIENT_RECORD"
* updatedAt ^definition = "Column UPDATED_AT of table PATIENT_RECORD."
```

### `os-mup-messungen` — representative excerpt (30 columns, not fully transcribed)

New composition this fixture exercises that #20/#21 didn't have a concrete example for: **precision + Foreign Key on the same column** (e.g. `zugId`, `protid`, `stornoMaid` — all `NUMBER(38)` columns that are also FKs). Per the general rule above, this is not a new decision: `.precision` is a sibling like any other non-`.value` fact, independent of whether the column also has FKs. Only `.value` is FK-exclusive.

`wertid` — PK + precision (no FK, no UNIQUE):
```
Before:
* wertid 1..1 decimal "Primary Key"
* wertid ^extension[+].url = ".../ext-sql-precision"
* wertid ^extension[=].valueString = "(38)"
* wertid ^extension[+].url = ".../ext-sql-is-pk"
* wertid ^extension[=].valueBoolean = true

After:
* wertid 1..1 BackboneElement "Primary Key"
* wertid ^definition = "Primary Key"
* wertid.value 1..1 decimal "Value of column WERTID"
* wertid.value ^definition = "Value of column WERTID."
* wertid.isPrimaryKey 1..1 boolean "Primary key member"
* wertid.isPrimaryKey = true
* wertid.isPrimaryKey ^definition = "True: column WERTID is a member of the primary key."
* wertid.precision 1..1 integer "Numeric precision"
* wertid.precision = 38
* wertid.precision ^definition = "Numeric precision of column WERTID."
```

`zugId` — precision + FK (no PK, no UNIQUE):
```
Before:
* zugId 0..1 Reference(OsMupZugaenge) ""
* zugId ^extension[+].url = ".../ext-sql-precision"
* zugId ^extension[=].valueString = "(38)"
* zugId ^extension[+].url = ".../ext-sql-fk-columns"
* zugId ^extension[=].extension[+].url = "targetColumn"
* zugId ^extension[=].extension[=].valueString = "zugId"

After:
* zugId 0..1 BackboneElement "Column ZUG_ID of table OS_MUP.MESSUNGEN"
* zugId ^definition = "Column ZUG_ID of table OS_MUP.MESSUNGEN."
* zugId.precision 1..1 integer "Numeric precision"
* zugId.precision = 38
* zugId.precision ^definition = "Numeric precision of column ZUG_ID."
* zugId.fk1 1..1 BackboneElement "Foreign key to OsMupZugaenge"
* zugId.fk1 ^definition = "Foreign key from column ZUG_ID to table OS_MUP.ZUGAENGE."
* zugId.fk1.reference 1..1 Reference(OsMupZugaenge) "Referenced row of OS_MUP.ZUGAENGE"
* zugId.fk1.reference ^definition = "Row of the referenced table OS_MUP.ZUGAENGE."
* zugId.fk1.targetColumn 1..1 string "Target column in OS_MUP.ZUGAENGE"
* zugId.fk1.targetColumn = "zugId"
* zugId.fk1.targetColumn ^definition = "Column of the referenced table OS_MUP.ZUGAENGE that column ZUG_ID references."
```
(No `.value` — the FK consumes that role, per #21. `.fk1.reference` also has no fixed value — it's the actual row's target reference, not a schema constant.)

`zeitpunkt`, `bem`, `komplikation`, `textvalue` and the other plain columns with no PK/UNIQUE/FK/precision fact are **unchanged** — they stay unwrapped primitives, exactly as today.

The remaining ~25 columns in this fixture (`methodenid`, `punktortid`, `dropEinhid`, `protid`, `dropInttagid`, `befundartid`, `einheitid`, `aufenthTherplanid`, `stornoMaid`, `fallid`, `validMaid`, `megsjobId`, `measuringmethod`, `localisation`, `unit`, `megsparameterid`, `primitivum`, `relevance`, `origin`, `felddefinition`, `subitemnummer`, `laufnummer`, `measurementstatusid`, `wert`, `documentsubid`) are each either "precision-only" or "precision+FK" — both patterns fully covered by the two worked examples above. Not transcribed individually; mechanical application of the general rule.

### `os-kern-fall` — representative excerpt (85 columns, not fully transcribed)

New composition this fixture exercises: **PK + UNIQUE + precision, all three on one column** (`fallid`), and a plain single-FK column (`stornoUserid`) alongside UNIQUE-only sibling members of the same composite constraint (`relativefallnr`, `stornoDatum`).

`fallid` — PK + UNIQUE (member of composite `UK2_FALL`) + precision, all three:
```
Before:
* fallid 1..1 decimal ""
* fallid ^extension[+].url = ".../ext-sql-precision"
* fallid ^extension[=].valueString = "(38)"
* fallid ^extension[+].url = ".../ext-sql-is-pk"
* fallid ^extension[=].valueBoolean = true
* fallid ^extension[+].url = ".../ext-sql-unique"
* fallid ^extension[=].valueString = "UK2_FALL [UNIQUE]"

After:
* fallid 1..1 BackboneElement "Column FALLID of table OS_KERN.FALL"
* fallid ^definition = "Column FALLID of table OS_KERN.FALL."
* fallid.value 1..1 decimal "Value of column FALLID"
* fallid.value ^definition = "Value of column FALLID."
* fallid.isPrimaryKey 1..1 boolean "Primary key member"
* fallid.isPrimaryKey = true
* fallid.isPrimaryKey ^definition = "True: column FALLID is a member of the primary key."
* fallid.uniqueKeyName 1..1 string "Unique key name"
* fallid.uniqueKeyName = "UK2_FALL"
* fallid.uniqueKeyName ^definition = "Name of the unique key constraint column FALLID belongs to."
* fallid.precision 1..1 integer "Numeric precision"
* fallid.precision = 38
* fallid.precision ^definition = "Numeric precision of column FALLID."
```

`stornoUserid` — plain single FK + precision (same pattern as `os-mup-messungen`'s `zugId`):
```
Before:
* stornoUserid 0..1 Reference(OsSysSecUser) ""
* stornoUserid ^extension[+].url = ".../ext-sql-precision"
* stornoUserid ^extension[=].valueString = "(38)"
* stornoUserid ^extension[+].url = ".../ext-sql-fk-columns"
* stornoUserid ^extension[=].extension[+].url = "targetColumn"
* stornoUserid ^extension[=].extension[=].valueString = "userId"

After:
* stornoUserid 0..1 BackboneElement "Column STORNO_USERID of table OS_KERN.FALL"
* stornoUserid ^definition = "Column STORNO_USERID of table OS_KERN.FALL."
* stornoUserid.precision 1..1 integer "Numeric precision"
* stornoUserid.precision = 38
* stornoUserid.precision ^definition = "Numeric precision of column STORNO_USERID."
* stornoUserid.fk1 1..1 BackboneElement "Foreign key to OsSysSecUser"
* stornoUserid.fk1 ^definition = "Foreign key from column STORNO_USERID to table OS_SYS.SEC_USER."
* stornoUserid.fk1.reference 1..1 Reference(OsSysSecUser) "Referenced row of OS_SYS.SEC_USER"
* stornoUserid.fk1.reference ^definition = "Row of the referenced table OS_SYS.SEC_USER."
* stornoUserid.fk1.targetColumn 1..1 string "Target column in OS_SYS.SEC_USER"
* stornoUserid.fk1.targetColumn = "userId"
* stornoUserid.fk1.targetColumn ^definition = "Column of the referenced table OS_SYS.SEC_USER that column STORNO_USERID references."
```

`relativefallnr` — UNIQUE-only (member of the same composite `UK2_FALL` as `fallid` and `stornoDatum`, no cross-column link marker between them, matches #10's existing precedent):
```
Before:
* relativefallnr 0..1 string ""
* relativefallnr ^maxLength = 30
* relativefallnr ^extension[+].url = ".../ext-sql-unique"
* relativefallnr ^extension[=].valueString = "UK2_FALL [UNIQUE]"

After:
* relativefallnr 0..1 BackboneElement "Column RELATIVEFALLNR of table OS_KERN.FALL"
* relativefallnr ^definition = "Column RELATIVEFALLNR of table OS_KERN.FALL."
* relativefallnr.value 0..1 string "Value of column RELATIVEFALLNR"
* relativefallnr.value ^maxLength = 30
* relativefallnr.value ^definition = "Value of column RELATIVEFALLNR."
* relativefallnr.uniqueKeyName 1..1 string "Unique key name"
* relativefallnr.uniqueKeyName = "UK2_FALL"
* relativefallnr.uniqueKeyName ^definition = "Name of the unique key constraint column RELATIVEFALLNR belongs to."
```

`stornoDatum` — UNIQUE-only, same composite key, different SQL type (`date`):
```
Before:
* stornoDatum 0..1 date ""
* stornoDatum ^extension[+].url = ".../ext-sql-unique"
* stornoDatum ^extension[=].valueString = "UK2_FALL [UNIQUE]"

After:
* stornoDatum 0..1 BackboneElement "Column STORNO_DATUM of table OS_KERN.FALL"
* stornoDatum ^definition = "Column STORNO_DATUM of table OS_KERN.FALL."
* stornoDatum.value 0..1 date "Value of column STORNO_DATUM"
* stornoDatum.value ^definition = "Value of column STORNO_DATUM."
* stornoDatum.uniqueKeyName 1..1 string "Unique key name"
* stornoDatum.uniqueKeyName = "UK2_FALL"
* stornoDatum.uniqueKeyName ^definition = "Name of the unique key constraint column STORNO_DATUM belongs to."
```

The remaining ~80 columns of this fixture are each one of the patterns already fully worked out above (plain unwrapped column, precision-only, precision+FK, UNIQUE-only, PK+UNIQUE+precision) or the CHECK-constraint invariants (`* obeys ...` block, entirely untouched by this migration — CHECK constraints already use FHIR's native constraint mechanism, not extensions). Not transcribed individually.

## Out of scope reminder

`Characteristics: #can-be-target` (the `ext-characteristics` extension, StructureDefinition-level) is untouched by this migration — see map #18's "Out of scope" section. Every worked example above keeps it unchanged at the top of the `Logical:` block.
