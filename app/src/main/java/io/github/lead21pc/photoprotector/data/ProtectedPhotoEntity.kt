package io.github.lead21pc.photoprotector.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "protected_photos",
    indices = [
        Index(value = ["vaultFileName"], unique = true),
        Index(value = ["originalUri"])
    ]
)
data class ProtectedPhotoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val vaultFileName: String,
    val displayName: String,
    val mimeType: String,
    val sha256: String,
    val sizeBytes: Long,
    val vaultLastModified: Long,
    val originalUri: String,
    val createdAt: Long,
    val lastVerifiedAt: Long,
    val lastRestoredUri: String? = null,
    val lastRestoredAt: Long? = null
)
