package fr.aphp.sashimi.adapter.cli

import fr.aphp.sashimi.application.TranscribeDdl
import io.quarkus.runtime.QuarkusApplication
import io.quarkus.runtime.annotations.QuarkusMain
import jakarta.inject.Inject
import org.eclipse.microprofile.config.ConfigProvider
import org.slf4j.LoggerFactory
import picocli.CommandLine
import java.io.File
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

    @Inject lateinit var transcribeDdl: TranscribeDdl

    override fun call(): Int {
        if (!input.exists()) {
            log.error("File not found: $input")
            return 1
        }

        log.info("Parsing SQL: $input (dialect=$dialect)")
        val request =
            TranscribeDdl.Request(
                sql = input.readText(),
                sourceName = input.toString(),
                dialectName = dialect,
                target = output.ifEmpty { input.absoluteFile.parent }, // absoluteFile resolves the relative path first
                stubMissingTargets = stubMissingTargets,
            )
        return if (transcribeDdl.transcribe(request)) 0 else 1
    }
}
