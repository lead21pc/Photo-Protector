package io.github.lead21pc.photoprotector.worker

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Append-only record of one export, so that a run stopped by the system (jobs are limited to about
 * 10 minutes) or killed with the process continues where it left off instead of starting over.
 */
internal class ExportJournal(private val file: File) {

    data class ExportedFile(val name: String, val sha256: String)

    private val _exported = linkedMapOf<Long, ExportedFile>()
    val exported: Map<Long, ExportedFile> get() = _exported

    var folder: Uri? = null
        private set

    /** Document that was being written when the previous run ended. Its content cannot be trusted. */
    var unfinished: Uri? = null
        private set

    /** Failures since the last photo that was exported successfully. */
    var consecutiveFailures = 0
        private set

    init {
        if (file.isFile) {
            // Text after the last newline is a record cut short by a crash.
            file.readText().substringBeforeLast('\n', "").lineSequence().forEach { apply(it.split('\t')) }
        }
    }

    fun recordFolder(uri: Uri) = append("folder", uri.toString())

    fun recordStart(uri: Uri) = append("start", uri.toString())

    fun recordDone(photoId: Long, exportedFile: ExportedFile) =
        append("done", photoId.toString(), exportedFile.sha256, exportedFile.name)

    fun recordFailure() = append("failure")

    fun delete() {
        file.delete()
    }

    private fun append(vararg fields: String) {
        // Providers choose the final file name, so do not rely on it being free of separators.
        val clean = fields.map { field -> field.filterNot { it.isISOControl() } }
        apply(clean)
        val directory = file.parentFile
        if (directory != null && !directory.isDirectory && !directory.mkdirs()) {
            throw IOException("Cannot create export journal directory")
        }
        file.appendText(clean.joinToString("\t", postfix = "\n"))
    }

    private fun apply(fields: List<String>) {
        when (fields[0]) {
            "folder" -> folder = Uri.parse(fields[1])
            "start" -> unfinished = Uri.parse(fields[1])
            "done" -> {
                _exported[fields[1].toLong()] = ExportedFile(name = fields[3], sha256 = fields[2])
                unfinished = null
                consecutiveFailures = 0
            }
            "failure" -> consecutiveFailures++
        }
    }

    companion object {
        private fun directory(context: Context) = File(context.filesDir, "export_journal")

        fun forWork(context: Context, workId: UUID) = ExportJournal(File(directory(context), "$workId.tsv"))

        /** Only call while no export is active. */
        fun deleteAll(context: Context) {
            directory(context).deleteRecursively()
        }
    }
}
