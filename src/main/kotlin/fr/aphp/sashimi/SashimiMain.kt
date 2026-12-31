package fr.aphp.sashimi

import fr.aphp.sashimi.domain.mapping.StructureDefinitionMapper
import fr.aphp.sashimi.parser.SqlTableParser
import fr.aphp.sashimi.writer.FshWriter
import io.quarkus.runtime.QuarkusApplication
import io.quarkus.runtime.annotations.QuarkusMain
import jakarta.inject.Inject
import org.eclipse.microprofile.config.ConfigProvider
import org.hl7.fhir.r4.model.StructureDefinition
import org.slf4j.LoggerFactory
import picocli.CommandLine
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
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
            createOutputDirectory(
                output.ifEmpty { input.absoluteFile.parent }, // absoluteFile resolves the relative path first
            ) ?: return 1

        val modelsWritten = result.successes.map { sd -> writeModel(outputDir, sd) }.all { it }
        val stubsWritten =
            !stubMissingTargets ||
                writeStubs(outputDir, structureDefinitionMapper.mapMissingTargets(tables, skippedTables))
        val allWritten = modelsWritten && stubsWritten

        return if (skippedStatements || result.failures.isNotEmpty() || !allWritten) 1 else 0
    }

    private fun createOutputDirectory(target: String): Path? {
        val reason =
            try {
                return Files.createDirectories(Path.of(target))
            } catch (e: IOException) {
                reasonFor(e)
            } catch (e: InvalidPathException) {
                e.reason
            }
        log.error("Cannot create output directory: $target ($reason)")
        return null
    }

    private fun writeModel(
        outputDir: Path,
        sd: StructureDefinition,
    ): Boolean {
        val file = outputDir.resolve(fileNameFor(sd))
        return try {
            Files.writeString(file, fshWriter.write(sd))
            log.info("FSH generated: $file")
            true
        } catch (e: IOException) {
            reportWriteFailure(file, e)
            false
        }
    }

    private fun writeStubs(
        outputDir: Path,
        stubs: List<StructureDefinition>,
    ): Boolean {
        var allWritten = true
        val written =
            stubs.mapNotNull { stub ->
                val file = outputDir.resolve(fileNameFor(stub))
                try {
                    Files.writeString(file, fshWriter.write(stub, isStub = true), CREATE_NEW)
                    file.fileName.toString()
                } catch (_: FileAlreadyExistsException) {
                    log.info("Skipping existing stub file: {}", file)
                    null
                } catch (e: IOException) {
                    reportWriteFailure(file, e)
                    allWritten = false
                    null
                }
            }
        if (written.isNotEmpty()) log.info("Generated stubs: {}", written.joinToString())
        return allWritten
    }

    private fun fileNameFor(sd: StructureDefinition) = "StructureDefinition-${sd.id}.fsh"

    private fun reportWriteFailure(
        file: Path,
        e: IOException,
    ) = log.error("Cannot write FSH file: $file (${reasonFor(e)})")

    // NIO messages often repeat only the path, which the log line already names.
    private fun reasonFor(e: IOException): String =
        when (e) {
            is FileAlreadyExistsException -> "a file with that name already exists"
            is AccessDeniedException -> "permission denied"
            is FileSystemException -> e.reason ?: e.javaClass.simpleName
            else -> e.message ?: e.javaClass.simpleName
        }
}
