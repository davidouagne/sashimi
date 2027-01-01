# Changelog

## [2.0.1](https://github.com/davidouagne/sashimi/compare/v2.0.0...v2.0.1) (2027-01-01)


### Regenerate your models

This release corrects models that misstated their DDL. Regenerate the models of:

* **tables with a unique index that contains the whole primary key, or a unique key whose columns are all mandatory.** This index no longer counts as a unique key. Its columns lose their `uniqueKeyName`, and the path of a column can change, for example from `validTo.value` to `validTo`. Update the instances and mappings that use it. If the index is on an expression or has a `WHERE` condition, its invariant disappears.
* **tables with a primary key column that is not declared `NOT NULL`.** Its element is now mandatory (`1..1`). An instance without a value for this column was accepted until now and becomes invalid.


### Bug Fixes

* **mapper:** make primary key columns mandatory ([867f411](https://github.com/davidouagne/sashimi/commit/867f4113cbd3825f2f2ca94c821bbc526daa67f4)), refs [#206](https://github.com/davidouagne/sashimi/issues/206)
* **parser:** skip unique indexes that a key already implies ([db9eca9](https://github.com/davidouagne/sashimi/commit/db9eca9194a805f383fae6eb9a6e738bdc9d83ea)), refs [#205](https://github.com/davidouagne/sashimi/issues/205)

## [2.0.0](https://github.com/davidouagne/sashimi/compare/v1.1.0...v2.0.0) (2027-01-01)


### ⚠ BREAKING CHANGES

* **parser:** the limits of some types have changed. With ORACLE, INTEGER, INT and SMALLINT become a decimal with a precision of 38. The maxLength of a binary column is now its length in base64. CHAR without a length has a maxLength of 1. Regenerate your models.
* from 2.0.0 on, the shape of the generated FSH follows semantic versioning. It differs from 1.x for some DDL, for example with unique indexes or Oracle RAW columns, so regenerate your models and review the differences.
* **parser:** the messages about dropped content have changed. Physical Details move from WARN to INFO, and "Discarded statements without Data Knowledge" is merged into "Ignored Physical Details". Warnings about comments, keys, indexes and ALTER TABLE now start with "Knowledge Loss at [line:column]:". Update any script that reads them.
* **parser:** a clause Sashimi does not know inside a CREATE TABLE no longer causes exit code 1. It is dropped and listed in the "Ignored Physical Details" line, at level INFO, formerly "Ignored Oracle physical clauses".
* **parser:** statements Sashimi does not read no longer cause exit code 1, and CREATE TABLE AS SELECT is no longer transcribed. If a script relies on exit code 1 to detect them, check the "Knowledge Loss" warnings instead.

### Features

* **parser:** keep only Data Knowledge in CREATE TABLE ([5b794af](https://github.com/davidouagne/sashimi/commit/5b794afce79274b3ebfb63a3d94dff7c4bdd70b0))
* **parser:** keep only statements that carry Data Knowledge ([1697083](https://github.com/davidouagne/sashimi/commit/16970832382d88ad53b0140e6388e61d425c65a9))
* **parser:** keep Oracle CHECK conditions jOOQ cannot read ([a0dc143](https://github.com/davidouagne/sashimi/commit/a0dc1432a5a1d12660d646774ed858884a4b46ca)), refs [#162](https://github.com/davidouagne/sashimi/issues/162)
* **parser:** read Oracle types with their standard meaning ([d9adc91](https://github.com/davidouagne/sashimi/commit/d9adc914f37708439e878793e8bc740a9b6880c5)), refs [#161](https://github.com/davidouagne/sashimi/issues/161)
* **parser:** report each Knowledge Loss with its location ([1a7cf72](https://github.com/davidouagne/sashimi/commit/1a7cf7223da6081a245a2d3f64af2528b8a0dbf7))
* **parser:** resolve foreign keys in their own schema first ([9c17909](https://github.com/davidouagne/sashimi/commit/9c179090c6a779d11ae6f2929f3fd958941667af)), refs [#158](https://github.com/davidouagne/sashimi/issues/158)
* **parser:** transcribe the columns that ALTER TABLE adds ([0ec781d](https://github.com/davidouagne/sashimi/commit/0ec781dce096e592e358cd72af386edf65c7288b)), refs [#175](https://github.com/davidouagne/sashimi/issues/175)
* transcribe unique indexes and constraint comments ([4e8de53](https://github.com/davidouagne/sashimi/commit/4e8de5314de4e48862db7fa40d4eb4503d0ad95c)), refs [#163](https://github.com/davidouagne/sashimi/issues/163)


### Bug Fixes

* **mapper:** map BIGINT to decimal instead of integer64 ([770a337](https://github.com/davidouagne/sashimi/commit/770a337bb7f5168fa3cf0ce51d23302e1ef7ec7f)), refs [#190](https://github.com/davidouagne/sashimi/issues/190)
* **mapper:** map TIMESTAMP WITH TIME ZONE to dateTime ([672026c](https://github.com/davidouagne/sashimi/commit/672026c1f91add2eddc21a8f29cb343ce51c847c)), refs [#191](https://github.com/davidouagne/sashimi/issues/191)
* **parser:** give BIGINT UNSIGNED a precision of 20 ([dcb7506](https://github.com/davidouagne/sashimi/commit/dcb75069d8a0a02f1ffc1c1f69332351893f5496)), refs [#196](https://github.com/davidouagne/sashimi/issues/196)
* **parser:** read MySQL UNSIGNED types as numbers ([6dc142a](https://github.com/davidouagne/sashimi/commit/6dc142ace6cc01b015642054201931391d407ea4)), refs [#192](https://github.com/davidouagne/sashimi/issues/192)
* **parser:** take the limits of each type from its database ([65f9ac1](https://github.com/davidouagne/sashimi/commit/65f9ac15af777282484aac4077f96784082698c5))


### Documentation

* guarantee the shape of the generated FSH from 2.0.0 ([bb7aa0d](https://github.com/davidouagne/sashimi/commit/bb7aa0d486918245ed06cbab035000fc366107aa))

## [1.1.0](https://github.com/davidouagne/sashimi/compare/v1.0.5...v1.1.0) (2026-12-21)


### Features

* document CHECK invariants from their DDL source text ([705de4a](https://github.com/davidouagne/sashimi/commit/705de4a82d8c6c5a7e99016e90d747acdf2bcd09)), refs [#116](https://github.com/davidouagne/sashimi/issues/116)
* **mapper:** translate supported SQL checks to FHIRPath ([6130430](https://github.com/davidouagne/sashimi/commit/6130430c687430755be2cc62d53c1fd4182a02bd)), refs [#147](https://github.com/davidouagne/sashimi/issues/147)
* **parser:** warn about unmatched and duplicate SQL comments ([8b3ee19](https://github.com/davidouagne/sashimi/commit/8b3ee19b8469332af2decadbf11b3cbe9a54b050)), refs [#145](https://github.com/davidouagne/sashimi/issues/145)
* **transcribe:** generate stubs for missing FK targets ([#117](https://github.com/davidouagne/sashimi/issues/117)) ([c2e8575](https://github.com/davidouagne/sashimi/commit/c2e8575a2c97b2ca096c37c33573048959f9f052))


### Bug Fixes

* apply constraints added by ALTER TABLE in file order ([1e7d010](https://github.com/davidouagne/sashimi/commit/1e7d0108d5a9a66e2defc603afee5ff032ba16e1)), refs [#114](https://github.com/davidouagne/sashimi/issues/114)
* **cli:** create missing transcribe output directories ([9c1f6ea](https://github.com/davidouagne/sashimi/commit/9c1f6ead40a08c4d81fa671847eaa942ceb8dede)), refs [#139](https://github.com/davidouagne/sashimi/issues/139)
* distinguish inline index names from Oracle index options ([3527329](https://github.com/davidouagne/sashimi/commit/35273296314a050dac8ba49e37c14be56c56ae42)), refs [#113](https://github.com/davidouagne/sashimi/issues/113)
* handle MySQL escapes and Oracle script boundaries ([a037083](https://github.com/davidouagne/sashimi/commit/a03708307e4d193b7be6ebdaa8939030baf3ddd8)), refs [#113](https://github.com/davidouagne/sashimi/issues/113)
* ignore Oracle physical clauses and isolate DDL parse failures ([f567e99](https://github.com/davidouagne/sashimi/commit/f567e996d269bb60565b1734648d24f8977a057a)), refs [#113](https://github.com/davidouagne/sashimi/issues/113)
* **mapper:** define every generated logical model element ([#118](https://github.com/davidouagne/sashimi/issues/118)) ([a8464fb](https://github.com/davidouagne/sashimi/commit/a8464fb138f6fd17b217c39d4e112fb31a9eb119))
* match column comments by resolved SQL names ([845e363](https://github.com/davidouagne/sashimi/commit/845e3636d719fba84189243ec9eca270db75cd51)), refs [#115](https://github.com/davidouagne/sashimi/issues/115)
* **parser:** name skipped key kind in warnings ([b96c227](https://github.com/davidouagne/sashimi/commit/b96c2276b0133056e54583d5b04b31993df223df)), refs [#151](https://github.com/davidouagne/sashimi/issues/151)
* **parser:** recover Oracle table and index storage attributes ([482795d](https://github.com/davidouagne/sashimi/commit/482795deab01e0abafedf860f427fdb1abd952e8)), refs [#142](https://github.com/davidouagne/sashimi/issues/142)
* **parser:** report each table name resolution once ([8768d04](https://github.com/davidouagne/sashimi/commit/8768d043d52113cc94e7d72cf3f25e4ef1a5816c)), refs [#152](https://github.com/davidouagne/sashimi/issues/152)
* **parser:** resolve table names across schema qualification ([fd42734](https://github.com/davidouagne/sashimi/commit/fd427343701f58fa4d0bc2f16249d1cdbc304ab1)), refs [#152](https://github.com/davidouagne/sashimi/issues/152)
* **parser:** skip keys with undeclared local columns ([4f94c43](https://github.com/davidouagne/sashimi/commit/4f94c437dfffa9c2e66cb4e6d4222dbe22225e2c)), refs [#151](https://github.com/davidouagne/sashimi/issues/151)
* preserve Oracle literals and identify rejected index targets ([d9f4623](https://github.com/davidouagne/sashimi/commit/d9f4623919d38ea8ef1b58f46609586e70e15e26)), refs [#113](https://github.com/davidouagne/sashimi/issues/113)
* preserve time for Oracle DATE columns ([603b5da](https://github.com/davidouagne/sashimi/commit/603b5daff32d803a74228d7a7d40042bf741f357)), refs [#112](https://github.com/davidouagne/sashimi/issues/112)
* **writer:** preserve multiline FSH text with escaped line breaks ([f7009d0](https://github.com/davidouagne/sashimi/commit/f7009d0a8bf9644374660917897052c1c4588b16)), refs [#154](https://github.com/davidouagne/sashimi/issues/154)


### Dependencies

* Bump io.quarkus from 4.0.2 to 4.0.2.1 ([660e57d](https://github.com/davidouagne/sashimi/commit/660e57de44aedc3a7e4336503a0de38f87d2b08a))
* Bump io.quarkus.platform:quarkus-bom from 4.0.2 to 4.0.2.1 ([7ecc342](https://github.com/davidouagne/sashimi/commit/7ecc3424b2541b613c23e9d0a2af1096c1143609))
* Bump org.fhir:ucum ([c824c60](https://github.com/davidouagne/sashimi/commit/c824c60f2ef039fc218ec0086af753182936e392))

## [1.0.5](https://github.com/davidouagne/sashimi/compare/v1.0.4...v1.0.5) (2026-12-14)


### Dependencies

* Bump gradle-wrapper ([a1479a7](https://github.com/davidouagne/sashimi/commit/a1479a7497e84e3da79c43fb64f05d862fcb8701))
* Bump org.jlleitschuh.gradle.ktlint from 14.2.0 to 15.0.1 ([0dc99ec](https://github.com/davidouagne/sashimi/commit/0dc99ec93e68e61a798a92e3d798eef99202c938))
* Bump the gradle-minor-patch group with 2 updates ([b9ae62a](https://github.com/davidouagne/sashimi/commit/b9ae62a355e14f2209d17841d8f4640a17cd832d))
* Bump the hapi-fhir group with 2 updates ([1ce8233](https://github.com/davidouagne/sashimi/commit/1ce8233c7700fcf1c5dadb325ba5a69dcdf341b1))
* Bump the quarkus group across 1 directory with 2 updates ([e994419](https://github.com/davidouagne/sashimi/commit/e9944194a53e2b8590a811d10e4a890c2dc3e9db))
* pin Kotlin to 2.4.21 until CodeQL supports Kotlin 2.5 ([1fcfad7](https://github.com/davidouagne/sashimi/commit/1fcfad72efcd6782c3f875713847fbdda204ac28))

## [1.0.4](https://github.com/davidouagne/sashimi/compare/v1.0.3...v1.0.4) (2026-11-30)


### Dependencies

* Bump io.quarkus from 4.0.0 to 4.0.1 in the quarkus group ([19c8dff](https://github.com/davidouagne/sashimi/commit/19c8dff20c4840a3e7c84842e9e6637dd78b56b6))
* Bump io.quarkus.platform:quarkus-bom from 3.40.1.2 to 4.0.1 ([ab39887](https://github.com/davidouagne/sashimi/commit/ab3988735c8716eebf131e77372a8d505c4cb4ee))

## [1.0.3](https://github.com/davidouagne/sashimi/compare/v1.0.2...v1.0.3) (2026-11-23)


### Dependencies

* Bump gradle-wrapper ([b200e79](https://github.com/davidouagne/sashimi/commit/b200e7945b3b844f69e211b5abcf8ea4a920b5fb))
* Bump hapiVersion from 8.12.1 to 9.0.0 ([7e28eb1](https://github.com/davidouagne/sashimi/commit/7e28eb115ef9e325d1c30ea4227046ff18e809a2))
* Bump io.quarkus from 3.40.1.2 to 4.0.0 ([bd5dbe9](https://github.com/davidouagne/sashimi/commit/bd5dbe9c9207a8f77398c2c51f39a9ee54a391fd))
* Bump org.jooq:jooq from 3.21.9 to 3.21.10 in the jooq group ([1ba584d](https://github.com/davidouagne/sashimi/commit/1ba584dae43736c9dd5e1edcc6d27ba848d4327e))
* force Guava 33.7.2-jre for GHSA-xxph-c9ww-hj94 ([28f89fa](https://github.com/davidouagne/sashimi/commit/28f89fa3618f094545a36db9f22612045133f827))
* raise Guava pin to 33.8.0-jre to stop downgrading HAPI 9 ([83700d3](https://github.com/davidouagne/sashimi/commit/83700d35fb1d31a57ffe05503c7754832f9635e3))

## [1.0.2](https://github.com/davidouagne/sashimi/compare/v1.0.1...v1.0.2) (2026-11-16)


### Dependencies

* Bump gradle-wrapper ([781fa96](https://github.com/davidouagne/sashimi/commit/781fa96927d6b989c7567b6bf6c69f5f08c9e7fc))
* Bump io.quarkus from 3.40.1.1 to 3.40.1.2 ([5a449c0](https://github.com/davidouagne/sashimi/commit/5a449c0afc7fb422c0d7cf1e9761dc20d829e10c))
* Bump io.quarkus.platform:quarkus-bom from 3.40.1.1 to 3.40.1.2 ([dd86fbb](https://github.com/davidouagne/sashimi/commit/dd86fbb34f2d27a44570255d4355146e10239881))

## [1.0.1](https://github.com/davidouagne/sashimi/compare/v1.0.0...v1.0.1) (2026-10-23)

Maintenance release: refreshed bundled dependencies, a correct `--version`, and the new automated release chain. No change to the `transcribe` CLI flags or to the generated FSH.

### Dependencies

The runner jar bundles its dependencies, so these updates only reach users through a release:

| Dependency | 1.0.0 | 1.0.1 |
|---|---|---|
| Quarkus (plugin + BOM) | 3.39.1 | 3.40.1.1 |
| HAPI FHIR (`hapi-fhir-base`, `hapi-fhir-structures-r4`) | 8.12.0 | 8.12.1 |
| jOOQ | 3.21.7 | 3.21.9 |
| SLF4J API | 2.0.18 | 2.0.20 |
| Kotlin | 2.4.10 | 2.4.21 |
| Gradle wrapper (build only) | 9.7.1 | 9.8.2 |

### Bug Fixes

* `sashimi --version` reports the real build version, read from the Quarkus application config. It used to be hard-coded to `1.0.0`.

### Build & release

* Releases are now cut by release-please from Conventional Commits. The version lives in `gradle.properties`, and each release attaches the runner jar and `checksums.txt`. The jar is then smoke-tested from the release itself (checksum, `--version`, `--help`, `transcribe`).
* CI is split into `lint` (ktlint + detekt), `test` (JaCoCo line-coverage gate at 85%) and `build` (runner-jar smoke), aggregated by `CI status`.
* Each PR gets a dependency review on the submitted Gradle graph: high-severity runtime vulnerabilities and strong-copyleft licences are blocked. Open Dependabot alerts are also audited weekly.
* Dependabot groups Quarkus, HAPI FHIR and jOOQ separately. Their patch and minor updates auto-merge once CI is green, and their bumps now trigger a release (`deps:` commits).
* Commit policy: rebase-only merges, a DCO sign-off and a Conventional Commit for every commit (see `docs/adr/0002-commit-policy.md`). `main` and `v*` tags are protected by rulesets (`docs/rulesets/`).

Details: `docs/adr/0003-ci-cd-chain.md`. Release assets now carry a `checksums.txt` verifiable with `sha256sum -c checksums.txt`.
