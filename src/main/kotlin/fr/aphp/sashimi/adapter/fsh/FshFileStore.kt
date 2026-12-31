package fr.aphp.sashimi.adapter.fsh

import fr.aphp.sashimi.application.LogicalModelStore
import jakarta.enterprise.context.ApplicationScoped
import org.hl7.fhir.r4.model.StructureDefinition
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW

/** Writes each Logical Model to its own `.fsh` file in the target directory. */
@ApplicationScoped
class FshFileStore(
    private val writer: FshWriter,
) : LogicalModelStore {
    private val log = LoggerFactory.getLogger(FshFileStore::class.java)

    override fun store(
        models: List<StructureDefinition>,
        stubs: List<StructureDefinition>,
        target: String,
    ): Boolean {
        val outputDir = createOutputDirectory(target) ?: return false
        val modelsWritten = models.map { writeModel(outputDir, it) }.all { it }
        val stubsWritten = writeStubs(outputDir, stubs)
        return modelsWritten && stubsWritten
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
            Files.writeString(file, writer.write(sd))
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
                    Files.writeString(file, writer.write(stub, isStub = true), CREATE_NEW)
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
