package com.example.speechnotes.diagnostics

import android.content.Context
import android.content.Intent

/** Debug builds run on-device experiments from `cache/diag/<plan>.json`; release builds have no diagnostics. */
object Diagnostics {
    fun maybeRun(context: Context, intent: Intent?): Boolean = false
}
