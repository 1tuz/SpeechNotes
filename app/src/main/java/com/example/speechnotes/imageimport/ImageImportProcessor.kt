package com.example.speechnotes.imageimport

import com.example.speechnotes.R
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.example.speechnotes.ui.ImageCrop
import com.example.speechnotes.ui.ImageCropSelection
import java.io.InputStream

/** Decodes a user supplied image with a bounded working size, honors EXIF orientation, then edits it. */
object ImageImportProcessor {
    private const val MAX_EDGE = 2800

    fun load(context: android.content.Context, uri: Uri, rotation: Int = 0, crop: ImageCrop = ImageCrop.Original, selection: ImageCropSelection? = null): Bitmap {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri).use { stream -> BitmapFactory.decodeStream(stream, null, bounds) }
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { context.getString(R.string.image_open_failed) }
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > MAX_EDGE) sample *= 2
        val bitmap = resolver.openInputStream(uri).use { stream ->
            BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error(context.getString(R.string.image_open_failed))
        val exifOrientation = resolver.openInputStream(uri).use(::orientation)
        val oriented = orient(bitmap, exifOrientation)
        val rotated = if (rotation % 360 == 0) oriented else {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(oriented, 0, 0, oriented.width, oriented.height, matrix, true).also {
                if (it !== oriented) oriented.recycle()
            }
        }
        return crop(rotated, crop, selection)
    }

    private fun orientation(stream: InputStream?): Int = runCatching {
        stream?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            ?: ExifInterface.ORIENTATION_NORMAL
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun orient(source: Bitmap, value: Int): Bitmap {
        val matrix = Matrix()
        when (value) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> { matrix.setRotate(180f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return source
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true).also {
            if (it !== source) source.recycle()
        }
    }

    private fun crop(source: Bitmap, crop: ImageCrop, selection: ImageCropSelection?): Bitmap {
        if (crop != ImageCrop.Custom) return source
        val rect = selection ?: return source
        val left = (rect.left.coerceIn(0f, 1f) * source.width).toInt().coerceIn(0, source.width - 1)
        val top = (rect.top.coerceIn(0f, 1f) * source.height).toInt().coerceIn(0, source.height - 1)
        val right = (rect.right.coerceIn(0f, 1f) * source.width).toInt().coerceIn(left + 1, source.width)
        val bottom = (rect.bottom.coerceIn(0f, 1f) * source.height).toInt().coerceIn(top + 1, source.height)
        val result = Bitmap.createBitmap(source, left, top, right - left, bottom - top)
        if (result !== source) source.recycle()
        return result
    }
}
