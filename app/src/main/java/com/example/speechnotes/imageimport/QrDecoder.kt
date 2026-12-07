package com.example.speechnotes.imageimport

import android.graphics.Bitmap
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer

/**
 * Local QR decoding over the exact bitmap the person is importing (their crop and rotation
 * included). Runs fully offline; a missing QR is the normal case, not an error.
 */
internal object QrDecoder {

    fun decode(bitmap: Bitmap): String? {
        if (bitmap.isRecycled || bitmap.width < 40 || bitmap.height < 40) return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return runCatching {
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            val reader = MultiFormatReader()
            val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(com.google.zxing.BarcodeFormat.QR_CODE))
            reader.setHints(hints)
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        }.onFailure { error ->
            if (error !is NotFoundException && error !is com.google.zxing.FormatException &&
                error !is com.google.zxing.ChecksumException
            ) {
                android.util.Log.w("SpeechNotesModels", "QR decode failed: ${error.message}")
            }
        }.getOrNull()
    }
}
