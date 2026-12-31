package fr.aphp.sashimi

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage
import com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackage
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.junit.AnalyzeClasses
import com.tngtech.archunit.junit.ArchTest
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.library.Architectures.onionArchitecture

private const val ROOT = "fr.aphp.sashimi"
private const val SQL_MODEL = "$ROOT.domain.sql.."
private const val MAPPING = "$ROOT.domain.mapping.."
private const val DOMAIN = "$ROOT.domain.."
private const val APPLICATION = "$ROOT.application.."
private const val CLI = "$ROOT.adapter.cli.."
private const val JOOQ = "$ROOT.adapter.jooq.."
private const val FSH = "$ROOT.adapter.fsh.."

/**
 * Enforces the hexagonal architecture of ADR-0007. ArchUnit reads bytecode, so it cannot
 * see the use of a Kotlin `const val`, which the compiler inlines.
 */
@AnalyzeClasses(packages = [ROOT], importOptions = [ImportOption.DoNotIncludeTests::class])
class ArchitectureTest {
    @ArchTest
    val dependenciesPointInwardsAndAdaptersIgnoreEachOther: ArchRule =
        onionArchitecture()
            .domainModels(SQL_MODEL)
            .domainServices(MAPPING)
            .applicationServices(APPLICATION)
            .adapter("cli", CLI)
            .adapter("jooq", JOOQ)
            .adapter("fsh", FSH)

    @ArchTest
    val everyClassBelongsToADeclaredLayer: ArchRule =
        classes().should().resideInAnyPackage(SQL_MODEL, MAPPING, APPLICATION, CLI, JOOQ, FSH)

    @ArchTest
    val domainUsesOnlyWhitelistedLibraries: ArchRule =
        classes()
            .that()
            .resideInAPackage(DOMAIN)
            .should()
            .onlyDependOnClassesThat(coreLibrariesAnd(DOMAIN))

    @ArchTest
    val applicationUsesOnlyWhitelistedLibraries: ArchRule =
        classes()
            .that()
            .resideInAPackage(APPLICATION)
            .should()
            .onlyDependOnClassesThat(
                coreLibrariesAnd(DOMAIN, APPLICATION, "jakarta.enterprise.context..", "jakarta.inject.."),
            )

    @ArchTest
    val onlyItsAdapterUsesJooq: ArchRule =
        noClasses()
            .that()
            .resideOutsideOfPackage(JOOQ)
            .should()
            .dependOnClassesThat()
            .resideInAPackage("org.jooq..")

    @ArchTest
    val onlyItsAdapterUsesPicocli: ArchRule =
        noClasses()
            .that()
            .resideOutsideOfPackage(CLI)
            .should()
            .dependOnClassesThat()
            .resideInAPackage("picocli..")

    /** Standard libraries without I/O, the logging facade and the FHIR model, plus [packages]. */
    private fun coreLibrariesAnd(vararg packages: String): DescribedPredicate<JavaClass> =
        resideInAnyPackage(
            "java.lang..",
            "java.math..",
            "java.util..",
            "kotlin..",
            "org.jetbrains.annotations..",
            "org.slf4j..",
            "org.hl7.fhir.r4.model..",
            *packages,
        ).and(resideOutsideOfPackage("kotlin.io.."))
}
