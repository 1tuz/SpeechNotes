package com.example.speechnotes

data class Note(
    val id: Long,
    val title: String,
    val text: String,
    val updatedAt: Long,
    val pinned: Boolean = false,
)

/** Pinned notes stay on top; inside each group the most recently updated note comes first. */
fun List<Note>.sortedForDisplay(): List<Note> =
    sortedWith(compareByDescending<Note> { it.pinned }.thenByDescending(Note::updatedAt))
