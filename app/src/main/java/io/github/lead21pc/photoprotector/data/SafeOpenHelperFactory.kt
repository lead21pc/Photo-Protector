package io.github.lead21pc.photoprotector.data

import android.content.Context
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Prevents Room/SQLite's default handler from silently deleting a corrupted database
 * without preserving evidence or signaling index recovery from the vault.
 */
class SafeOpenHelperFactory(
    private val appContext: Context,
    private val rebuildMarkerFile: File,
    private val onCorruptionDetected: () -> Unit = {}
) : SupportSQLiteOpenHelper.Factory {

    private val delegate = FrameworkSQLiteOpenHelperFactory()

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val originalCallback = configuration.callback
        val wrappedCallback = object : SupportSQLiteOpenHelper.Callback(originalCallback.version) {
            override fun onConfigure(db: SupportSQLiteDatabase) {
                originalCallback.onConfigure(db)
            }

            override fun onCreate(db: SupportSQLiteDatabase) {
                originalCallback.onCreate(db)
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                originalCallback.onUpgrade(db, oldVersion, newVersion)
            }

            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                originalCallback.onDowngrade(db, oldVersion, newVersion)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                originalCallback.onOpen(db)
            }

            override fun onCorruption(db: SupportSQLiteDatabase) {
                val dbPath = db.path
                try {
                    if (db.isOpen) {
                        db.close()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Could not close corrupted DB cleanly: ${e.javaClass.simpleName}")
                }

                val targetFile = if (!dbPath.isNullOrBlank() && dbPath != ":memory:") {
                    File(dbPath)
                } else {
                    configuration.name?.let { appContext.getDatabasePath(it) }
                }

                if (targetFile != null && targetFile.exists()) {
                    preserveCorruptFiles(targetFile)
                }

                markRebuildNeeded()
                onCorruptionDetected()
            }
        }

        val customConfig = SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
            .name(configuration.name)
            .callback(wrappedCallback)
            .noBackupDirectory(configuration.useNoBackupDirectory)
            .allowDataLossOnRecovery(configuration.allowDataLossOnRecovery)
            .build()

        return delegate.create(customConfig)
    }

    private fun preserveCorruptFiles(dbFile: File) {
        val timestamp = System.currentTimeMillis()
        val parent = dbFile.parentFile ?: return
        val suffixes = listOf("", "-wal", "-shm", "-journal")
        for (suffix in suffixes) {
            val source = File(parent, dbFile.name + suffix)
            if (!source.exists()) continue
            val backup = File(parent, "${dbFile.name}.corrupt-$timestamp$suffix")
            try {
                Files.move(source.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to preserve corrupt DB artifact ${source.name}: ${e.javaClass.simpleName}")
                try {
                    source.copyTo(backup, overwrite = true)
                    source.delete()
                } catch (copyError: Exception) {
                    Log.e(TAG, "Fallback copy failed for ${source.name}: ${copyError.javaClass.simpleName}")
                }
            }
        }
    }

    private fun markRebuildNeeded() {
        try {
            rebuildMarkerFile.parentFile?.mkdirs()
            rebuildMarkerFile.writeText(System.currentTimeMillis().toString())
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write rebuild marker: ${e.javaClass.simpleName}")
        }
    }

    companion object {
        private const val TAG = "SafeOpenHelperFactory"
    }
}
