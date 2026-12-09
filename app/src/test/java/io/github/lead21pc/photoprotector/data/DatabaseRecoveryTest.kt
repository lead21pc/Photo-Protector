package io.github.lead21pc.photoprotector.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import io.github.lead21pc.photoprotector.storage.VaultCoordinator
import io.github.lead21pc.photoprotector.storage.VaultStorage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DatabaseRecoveryTest {

    private var dbToClose: ProtectedPhotosDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
    }

    @Test
    fun corruptedOrReplacedDatabasePreservesVaultBytesAndRebuildsIndex() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "recovery_test_${UUID.randomUUID()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        val vaultDir = File(context.filesDir, "vault_recovery_${UUID.randomUUID()}")
        val markerFile = File(context.filesDir, "marker_${UUID.randomUUID()}")
        val storage = VaultStorage(vaultDir) { }

        fun openDb(): ProtectedPhotosDatabase =
            Room.databaseBuilder(context, ProtectedPhotosDatabase::class.java, dbName)
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .openHelperFactory(SafeOpenHelperFactory(context, markerFile))
                .allowMainThreadQueries()
                .build()

        val photo1Bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 10, 20, 30, 40)
        val photo2Bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 11, 22, 33, 44)

        val db1 = openDb()
        dbToClose = db1
        val coordinator1 = VaultCoordinator(storage, db1.photoDao(), markerFile)

        val op1 = UUID.randomUUID()
        val op2 = UUID.randomUUID()
        val out1 = coordinator1.protectFromSource(
            operationId = op1,
            originalUri = "content://media/external/images/1",
            displayName = "sunrise.jpg",
            resolverMimeType = "image/jpeg"
        ) { ByteArrayInputStream(photo1Bytes) }
        val out2 = coordinator1.protectFromSource(
            operationId = op2,
            originalUri = "content://media/external/images/2",
            displayName = "receipt.png",
            resolverMimeType = "image/png"
        ) { ByteArrayInputStream(photo2Bytes) }

        val originalRows = db1.photoDao().getAll()
        assertEquals(2, originalRows.size)
        db1.close()
        dbToClose = null

        // Corrupt SQLite pages after the 100-byte header so SQLite opens, hits corrupt B-tree pages, and triggers onCorruption.
        val bytesLen = dbFile.length()
        val corruptStart = if (bytesLen > 4096L) 4096L else 100L
        val corruptLen = (bytesLen - corruptStart).toInt().coerceAtLeast(256)
        RandomAccessFile(dbFile, "rw").use { raf ->
            raf.seek(corruptStart)
            raf.write(ByteArray(corruptLen) { 0x5A })
        }

        // Reopen with SafeOpenHelperFactory: must preserve corrupt artifact, mark rebuild, and never delete .vault files.
        val db2 = openDb()
        dbToClose = db2
        val coordinator2 = VaultCoordinator(storage, db2.photoDao(), markerFile)

        // Accessing the DB triggers SQLite corruption detection and recreates an empty DB after preserving the corrupt file.
        val rowsAfterOpen = try {
            db2.photoDao().getAll()
        } catch (e: Exception) {
            throw AssertionError(
                "Query after DB corruption failed (markerExists=${markerFile.exists()}, dbSize=${dbFile.length()}, corruptFiles=${dbFile.parentFile?.listFiles { f -> f.name.startsWith("$dbName.corrupt-") }?.size ?: 0}): ${e.message}",
                e
            )
        }
        assertEquals(0, rowsAfterOpen.size)
        assertTrue(markerFile.exists())
        val preservedCorruptFiles = dbFile.parentFile?.listFiles { f ->
            f.name.startsWith("$dbName.corrupt-")
        } ?: emptyArray()
        assertTrue(preservedCorruptFiles.isNotEmpty())

        // Both .vault files MUST still be intact on disk!
        val vaultFile1 = storage.resolveVaultFile(storage.vaultFileNameFor(op1))!!
        val vaultFile2 = storage.resolveVaultFile(storage.vaultFileNameFor(op2))!!
        assertTrue(photo1Bytes.contentEquals(vaultFile1.readBytes()))
        assertTrue(photo2Bytes.contentEquals(vaultFile2.readBytes()))

        // Startup maintenance must rebuild the index from sidecars + vault bytes.
        val summary = coordinator2.startupMaintenance()
        assertTrue(summary.triggeredByCorruption)
        assertEquals(2, summary.recoveredCount)
        assertTrue(!markerFile.exists())

        val rebuiltRows = db2.photoDao().getAll()
        assertEquals(2, rebuiltRows.size)
        val restored1 = rebuiltRows.first { it.vaultFileName == storage.vaultFileNameFor(op1) }
        val restored2 = rebuiltRows.first { it.vaultFileName == storage.vaultFileNameFor(op2) }
        assertEquals("sunrise.jpg", restored1.displayName)
        assertEquals("image/jpeg", restored1.mimeType)
        assertEquals("receipt.png", restored2.displayName)
        assertEquals("image/png", restored2.mimeType)
        assertEquals("content://media/external/images/1", restored1.originalUri)
        assertEquals("content://media/external/images/2", restored2.originalUri)
    }
}
