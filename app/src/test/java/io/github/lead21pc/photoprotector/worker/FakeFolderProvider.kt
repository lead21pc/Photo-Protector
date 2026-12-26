package io.github.lead21pc.photoprotector.worker

import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import org.robolectric.Robolectric

/** A real DocumentsProvider over a temp directory, like the ones behind SD cards and USB drives. */
class FakeFolderProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(emptyArray())

    override fun queryChildDocuments(parentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(emptyArray())

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(arrayOf(Document.COLUMN_DISPLAY_NAME)).apply { addRow(arrayOf(fileFor(documentId).name)) }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        documentId.startsWith(parentDocumentId)

    override fun createDocument(parentId: String, mimeType: String, displayName: String): String {
        if (denyAccess) throw SecurityException("Grant revoked")
        val target = File(fileFor(parentId), displayName.replace(':', '_'))
        check(!target.exists()) { "Export must not reuse ${target.name}" }
        if (mimeType == Document.MIME_TYPE_DIR) target.mkdir() else target.createNewFile()
        return "$parentId/${target.name}"
    }

    override fun deleteDocument(documentId: String) {
        if (!fileFor(documentId).deleteRecursively()) throw FileNotFoundException(documentId)
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = fileFor(documentId)
        if (mode.contains('w')) {
            onWrite(file)
        } else if (corruptWrites) {
            file.appendBytes(byteArrayOf(0))
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    private fun fileFor(documentId: String) = File(root.parentFile, documentId)

    companion object {
        private const val AUTHORITY = "io.github.lead21pc.photoprotector.test.folder"
        lateinit var root: File
        var denyAccess = false
        var corruptWrites = false
        var onWrite: (File) -> Unit = {}

        val treeUri: Uri get() = DocumentsContract.buildTreeDocumentUri(AUTHORITY, root.name)

        fun install(directory: File) {
            root = directory
            denyAccess = false
            corruptWrites = false
            onWrite = {}
            Robolectric.buildContentProvider(FakeFolderProvider::class.java).create(
                ProviderInfo().apply {
                    authority = AUTHORITY
                    exported = true
                    grantUriPermissions = true
                    readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                    writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
                }
            )
        }
    }
}
