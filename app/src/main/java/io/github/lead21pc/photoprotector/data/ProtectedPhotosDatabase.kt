package io.github.lead21pc.photoprotector.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [ProtectedPhotoEntity::class],
    version = 1,
    exportSchema = true
)
abstract class ProtectedPhotosDatabase : RoomDatabase() {
    abstract fun photoDao(): PhotoDao
}
