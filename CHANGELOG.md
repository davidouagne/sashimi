# Changelog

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
