package io.github.lead21pc.photoprotector.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotoDao {
    @Insert
    suspend fun insert(photo: ProtectedPhotoEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(photo: ProtectedPhotoEntity): Long

    @Query("SELECT * FROM protected_photos WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): ProtectedPhotoEntity?

    @Query("SELECT * FROM protected_photos WHERE vaultFileName = :vaultFileName LIMIT 1")
    suspend fun findByVaultFileName(vaultFileName: String): ProtectedPhotoEntity?

    @Query("SELECT * FROM protected_photos WHERE originalUri = :originalUri ORDER BY id ASC")
    suspend fun findByOriginalUri(originalUri: String): List<ProtectedPhotoEntity>

    @Query("SELECT vaultFileName FROM protected_photos")
    suspend fun allVaultFileNames(): List<String>

    @Query("SELECT * FROM protected_photos ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<ProtectedPhotoEntity>>

    @Query("SELECT * FROM protected_photos ORDER BY createdAt DESC, id DESC")
    suspend fun getAll(): List<ProtectedPhotoEntity>

    @Query("UPDATE protected_photos SET lastVerifiedAt = :lastVerifiedAt, vaultLastModified = :vaultLastModified WHERE id = :id")
    suspend fun updateVerification(id: Long, lastVerifiedAt: Long, vaultLastModified: Long)

    @Query("UPDATE protected_photos SET lastRestoredUri = :restoredUri, lastRestoredAt = :restoredAt WHERE id = :id")
    suspend fun recordRestore(id: Long, restoredUri: String, restoredAt: Long)

    @Query("DELETE FROM protected_photos WHERE id = :id")
    suspend fun deleteById(id: Long): Int
}
