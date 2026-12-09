package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotoDao {
    @Query("SELECT * FROM protected_photos WHERE isDeleted = 0 ORDER BY createdTimestamp DESC")
    fun getAllPhotos(): Flow<List<PhotoEntity>>

    @Query("SELECT * FROM protected_photos WHERE isDeleted = 1 ORDER BY deletedTimestamp DESC")
    fun getRecycleBinPhotos(): Flow<List<PhotoEntity>>

    @Query("SELECT * FROM protected_photos")
    suspend fun getPhotosList(): List<PhotoEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPhoto(photo: PhotoEntity): Long

    @Query("DELETE FROM protected_photos WHERE id = :id")
    suspend fun deletePhotoById(id: Long)

    @Query("SELECT * FROM protected_photos WHERE sha256 = :sha256 LIMIT 1")
    suspend fun getPhotoByHash(sha256: String): PhotoEntity?

    @Query("SELECT * FROM protected_photos WHERE id = :id LIMIT 1")
    suspend fun getPhotoById(id: Long): PhotoEntity?

    // --- Audit Log Queries ---
    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC")
    fun getAllAuditLogs(): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC")
    suspend fun getAuditLogsList(): List<AuditLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAuditLog(log: AuditLogEntity): Long

    @Query("DELETE FROM audit_logs WHERE id = :id")
    suspend fun deleteAuditLogById(id: Long)

    @Query("DELETE FROM audit_logs WHERE timestamp < :olderThanTimestamp")
    suspend fun deleteAuditLogsOlderThan(olderThanTimestamp: Long)
}

