package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "protected_photos")
data class PhotoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val originalUri: String,
    val backupUri: String,
    val displayName: String,
    val sha256: String,
    val createdTimestamp: Long,
    val status: String = "HEALTHY",
    val restoredTimestamp: Long = 0L
)
