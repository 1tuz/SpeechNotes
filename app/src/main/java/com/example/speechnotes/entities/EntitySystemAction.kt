package com.example.speechnotes.entities

/**
 * A system-level action requested from contextual entity UI. The screens emit these; the activity
 * executes them against installed apps, so every target change happens with the user's consent in
 * the receiving app (calendar pre-fill, dialer, mail client, browser or maps).
 */
sealed interface EntitySystemAction {

    /** Pre-fills any installed calendar app via CalendarContract; the user confirms there. */
    data class Calendar(
        val title: String,
        val beginMillis: Long,
        val endMillis: Long?,
        val location: String? = null,
        val description: String? = null,
    ) : EntitySystemAction

    /** Schedules a local notification reminder at an exact time. */
    data class Reminder(val timeMillis: Long, val label: String, val noteId: Long? = null) : EntitySystemAction

    /** Opens the original URL, whole and untouched, in the app the person chose for it. */
    data class Url(val url: String) : EntitySystemAction

    /** Opens the system dialer with the number pre-filled; no CALL permission is requested. */
    data class Dial(val phone: String) : EntitySystemAction

    /** Opens the preferred mail client with the addressee pre-filled. */
    data class Email(val to: String) : EntitySystemAction

    /** Opens maps for an address or "lat,long" coordinates. */
    data class Map(val query: String) : EntitySystemAction
}
