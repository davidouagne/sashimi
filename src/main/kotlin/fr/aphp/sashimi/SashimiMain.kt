package fr.aphp.sashimi

import fr.aphp.sashimi.mapper.StructureDefinitionMapper
import fr.aphp.sashimi.parser.SqlTableParser
import fr.aphp.sashimi.writer.FshWriter
import io.quarkus.runtime.QuarkusApplication
import io.quarkus.runtime.annotations.QuarkusMain
import jakarta.inject.Inject
import org.eclipse.microprofile.config.ConfigProvider
import org.slf4j.LoggerFactory
import picocli.CommandLine
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.concurrent.Callable

@QuarkusMain
class SashimiMain : QuarkusApplication {
    @Inject
    lateinit var factory: CommandLine.IFactory

    override fun run(vararg args: String): Int = CommandLine(SashimiCommand::class.java, factory).execute(*args)
}

// Root command
@CommandLine.Command(
    name = "sashimi",
    mixinStandardHelpOptions = true,
    versionProvider = SashimiVersionProvider::class,
    subcommands = [TranscribeCommand::class],
)
class SashimiCommand

// Single source of truth for --version: the Gradle project version (gradle.properties,
// bumped by release-please), which the Quarkus build records as quarkus.application.version.
class SashimiVersionProvider : CommandLine.IVersionProvider {
    override fun getVersion(): Array<String> =
        arrayOf(
            ConfigProvider
                .getConfig()
                .getOptionalValue("quarkus.application.version", String::class.java)
                .orElse("unknown"),
        )
}

@CommandLine.Command(name = "transcribe", description = ["Transcribe a SQL DDL file into FHIR StructureDefinitions in FSH format."])
class TranscribeCommand : Callable<Int> {
    private val log = LoggerFactory.getLogger(TranscribeCommand::class.java)

    @CommandLine.Option(
        names = ["-i", "--input"],
        required = true,
        description = ["SQL DDL input file to transcribe (CREATE TABLE statements)"],
    )
    lateinit var input: File

    @CommandLine.Option(
        names = ["-o", "--output"],
        description = ["Output directory for generated .fsh files (default: current directory)"],
        defaultValue = "",
    )
    lateinit var output: String

    @CommandLine.Option(
        names = ["--dialect"],
        description = ["SQL dialect: POSTGRES | MYSQL | ORACLE | DEFAULT"],
        defaultValue = "DEFAULT",
    )
    lateinit var dialect: String

    @CommandLine.Option(
        names = ["--stub-missing-targets"],
        description = [
            "Generate minimal models for missing foreign key targets.",
            "Existing files are never overwritten by a stub.",
        ],
    )
    var stubMissingTargets = false

    @CommandLine.Option(
        names = ["-h", "--help", "-?", "-help"],
        usageHelp = true,
        description = [
            "Usage: sashimi transcribe [OPTIONS]\n" +
                "\n" +
                "  Transcribe a SQL DDL file into FHIR StructureDefinitions in FSH format.\n" +
                "  Parses CREATE TABLE statements and maps columns and foreign\n" +
                "  keys to FHIR element definitions.\n" +
                "\n" +
                "Options:\n" +
                "  -i, --input FILE                SQL DDL input file to transcribe\n" +
                "                                  (CREATE TABLE statements).  [required]\n" +
                "  -o, --output DIR                Output directory for generated .fsh files.\n" +
                "                                  [default: current directory]\n" +
                "  --dialect DIALECT               SQL dialect for parsing and type mapping.\n" +
                "                                  Supported values: POSTGRES | MYSQL | ORACLE | DEFAULT.\n" +
                "                                  [default: DEFAULT]\n" +
                "  --stub-missing-targets          Generate minimal models for missing foreign key targets.\n" +
                "                                  Existing files are never overwritten by a stub.\n" +
                "  -h, --help, -?, -help           Show this message and exit.\n" +
                "\n" +
                "Examples:\n" +
                "  sashimi transcribe -i schema.sql\n" +
                "  sashimi transcribe -i schema.sql -o src/main/fsh --dialect POSTGRES\n",
        ],
    )
    var help: Boolean = false

    @Inject lateinit var sqlTableParser: SqlTableParser

    // jOOQ
    @Inject lateinit var structureDefinitionMapper: StructureDefinitionMapper

    @Inject lateinit var fshWriter: FshWriter

    override fun call(): Int {
        if (!input.exists()) {
            log.error("File not found: $input")
            return 1
        }

        log.info("Parsing SQL: $input (dialect=$dialect)")
        val (tables, skippedStatements, skippedTables) = sqlTableParser.parseWithDiagnostics(input.readText(), dialect)
        log.info("${tables.size} table(s) detected")

        val result = structureDefinitionMapper.map(tables)

        result.failures.forEach { failure ->
            log.error("Table '${failure.tableName}' skipped: ${failure.exception.message ?: failure.exception.toString()}")
        }

        if (result.successes.isEmpty()) {
            log.error("No StructureDefinition generated from $input")
            return 1
        }

        val outputDir =
            output.ifEmpty {
                input.absoluteFile.parentFile.absolutePath // absoluteFile resolves the relative path first
            }

        result.successes.forEach { sd ->
            val fsh = fshWriter.write(sd)

            val outputFile = "${outputDir + File.separator}StructureDefinition-${sd.id}.fsh"
            File(outputFile).writeText(fsh)
            log.info("FSH generated: $outputFile")
        }

        if (stubMissingTargets) {
            val written =
                structureDefinitionMapper.mapMissingTargets(tables, skippedTables).mapNotNull { stub ->
                    val file = File(outputDir, "StructureDefinition-${stub.id}.fsh")
                    try {
                        Files.writeString(file.toPath(), fshWriter.write(stub, isStub = true), CREATE_NEW)
                        file.name
                    } catch (_: FileAlreadyExistsException) {
                        log.info("Skipping existing stub file: {}", file)
                        null
                    }
                }
            if (written.isNotEmpty()) log.info("Generated stubs: {}", written.joinToString())
        }

        return if (skippedStatements || result.failures.isNotEmpty()) 1 else 0
    }
}
