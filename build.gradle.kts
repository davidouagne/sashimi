
plugins {
    kotlin("jvm") version "2.4.21"
    id("io.quarkus") version "4.0.2.1"
    id("org.jlleitschuh.gradle.ktlint") version "15.0.1"
    id("io.gitlab.arturbosch.detekt") version "1.23.8"
    jacoco
}

group = "fr.aphp"
// `version` comes from gradle.properties, bumped by release-please (ADR-0003).

repositories {
    mavenCentral()
}

val quarkusVersion = "4.0.2.1"
val hapiVersion = "9.0.1"
val jooqVersion = "3.21.10"

dependencies {
    // quarkus
    implementation(enforcedPlatform("io.quarkus.platform:quarkus-bom:$quarkusVersion"))
    implementation("io.quarkus:quarkus-kotlin")
    implementation("io.quarkus:quarkus-picocli")
    implementation("io.quarkus:quarkus-arc")

    // Logging
    implementation("org.slf4j:slf4j-api:2.0.20")

    // jOOQ – parseur SQL standalone (pas besoin de datasource)
    implementation("org.jooq:jooq:$jooqVersion")

    // HAPI FHIR R4 – modèle objet + structures
    implementation("ca.uhn.hapi.fhir:hapi-fhir-base:$hapiVersion")
    implementation("ca.uhn.hapi.fhir:hapi-fhir-structures-r4:$hapiVersion")

    // Sérialization JSON (utilisé par HAPI en interne)
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")

    // Tests
    testImplementation(kotlin("test"))
    testImplementation("org.fhir:ucum:1.0.12")
    testImplementation("ca.uhn.hapi.fhir:hapi-fhir-caching-caffeine:$hapiVersion")
    testImplementation("com.tngtech.archunit:archunit-junit6:1.5.1") // architecture rules (ADR-0007)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// GHSA-xxph-c9ww-hj94 (high): the enforced Quarkus BOM 3.40.x pins Guava
// 33.6.0-jre (fixed in 33.7.2-jre). Its constraint is forced, so this rule can
// only pin, never set a floor: keep it at least as high as what other
// dependencies ask for (HAPI 9 asks for 33.8.0-jre), or it downgrades them.
// Drop once the platform moves to a BOM with a patched Guava (4.0.x ships 33.7.2+).
val guavaVersion = "33.8.0-jre"
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "com.google.guava" && requested.name == "guava") {
            useVersion(guavaVersion)
            because("GHSA-xxph-c9ww-hj94: Guava <= 33.7.1 is vulnerable")
        }
    }
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
    finalizedBy(tasks.jacocoTestReport)
}

jacoco {
    toolVersion = "0.8.16"
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

// Coverage gate run by the CI `test` job (ADR-0003): a floor to raise over time.
tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.test)
    violationRules {
        rule {
            limit {
                counter = "LINE"
                minimum = "0.85".toBigDecimal()
            }
        }
    }
}

detekt {
    buildUponDefaultConfig = true
    autoCorrect = false
    config.setFrom(files("config/detekt/detekt.yml"))
    baseline = file("config/detekt/baseline.xml")
}
