package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "protected_photos")
data class PhotoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val originalUri: String,
    val backupUri: String,
    val backupUri2: String = "",
    val displayName: String,
    val sha256: String,
    val createdTimestamp: Long,
    val status: String = "HEALTHY",
    val backup1Status: String = "HEALTHY",
    val backup2Status: String = "HEALTHY",
    val restoredTimestamp: Long = 0L,
    val isDeleted: Boolean = false,
    val deletedTimestamp: Long = 0L,
    val description: String = "",
    val tags: String = "",
    val category: String = "Personal"
)
