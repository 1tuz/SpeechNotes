package com.example.speechnotes.ui

import com.example.speechnotes.R

/** A model card description keeps settings reusable for speech, correction, embedding and OCR models. */
data class ModelCardUi(
    val title: String,
    val installed: Boolean,
    val progress: Int? = null,
    val error: String? = null,
    val category: String? = null,
    val icon: Int = R.drawable.ic_sparkles_24,
    val installedSizeBytes: Long? = null,
    val onDownload: () -> Unit,
    val onDelete: () -> Unit,
    /** Size the download occupies once installed; shown so "not installed" states still tell the price. */
    val expectedSizeBytes: Long? = null,
    /** True while a finished download that lost its install receipt is being verified. */
    val checking: Boolean = false,
    /** What stops working if the user deletes this model. */
    val effectWhenRemoved: String = "",
    /** True when "download all" will install this model right after the current one. */
    val queued: Boolean = false,
    /** Optional packages remain available in settings without blocking first-run setup. */
    val optional: Boolean = false,
    val showInSetup: Boolean = false,
)

/** Pages of the settings stack; [Main] is the entry point. */
enum class SettingsPage { Main, Palettes, Recognition, Dictionary, Models }
