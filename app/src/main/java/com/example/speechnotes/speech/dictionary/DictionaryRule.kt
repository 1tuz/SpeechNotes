package com.example.speechnotes.speech.dictionary

/** One user rule fixing a recurring recognition mistake, e.g. `квен` → `Qwen`. */
data class DictionaryRule(
    val id: Long,
    val source: String,
    val replacement: String,
    val enabled: Boolean = true,
)
