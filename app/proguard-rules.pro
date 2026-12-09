# Room & WorkManager reflection safety under R8
-keepclassmembers class * extends androidx.room.RoomDatabase {
    void <init>();
}
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
