package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import java.io.InputStream

object BitmapUtils {

    fun loadScaledBitmap(context: Context, uriString: String, maxDimension: Int): Bitmap? {
        val uri = Uri.parse(uriString)
        var inputStream: InputStream? = null
        try {
            // First decode with inJustDecodeBounds=true to check dimensions
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            inputStream = context.contentResolver.openInputStream(uri)
            BitmapFactory.decodeStream(inputStream, null, options)
            inputStream?.close()

            // Calculate sample size
            options.inSampleSize = calculateInSampleSize(options, maxDimension, maxDimension)
            options.inJustDecodeBounds = false

            // Decode bitmap with inSampleSize set
            inputStream = context.contentResolver.openInputStream(uri)
            val result = BitmapFactory.decodeStream(inputStream, null, options)
            inputStream?.close()
            return result
        } catch (e: Exception) {
            Log.e("BitmapUtils", "Failed to load scaled bitmap for URI: $uriString", e)
            return null
        } finally {
            try {
                inputStream?.close()
            } catch (ex: Exception) {
                // ignore
            }
        }
    }

    private fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val (height: Int, width: Int) = options.outHeight to options.outWidth
        var inSampleSize = 1

        if (height > reqHeight || width > reqWidth) {
            val halfHeight: Int = height / 2
            val halfWidth: Int = width / 2

            // Calculate the largest inSampleSize value that is a power of 2 and keeps both
            // height and width larger than the requested height and width.
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }
}
