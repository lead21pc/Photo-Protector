package com.example.data

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class PhotoVerificationWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        Log.d("VerificationWorker", "Starting periodic background photo verification...")
        return try {
            val repository = PhotoRepository(applicationContext)
            val verifiedPhotos = repository.verifyAllPhotos()
            Log.d("VerificationWorker", "Photo verification completed. Verified ${verifiedPhotos.size} items.")
            Result.success()
        } catch (e: Exception) {
            Log.e("VerificationWorker", "Error verifying photos in worker: ${e.message}", e)
            Result.retry()
        }
    }
}
