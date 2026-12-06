package com.example.speechnotes

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build

/** Shared contract for launcher shortcuts and MainActivity navigation. */
object ShortcutNavigation {
    const val ACTION_START_DICTATION = "com.example.speechnotes.action.START_DICTATION"
    const val ACTION_NEW_NOTE = "com.example.speechnotes.action.NEW_NOTE"
    const val ACTION_SEARCH_NOTES = "com.example.speechnotes.action.SEARCH_NOTES"
    const val ACTION_CONTINUE_DRAFT = "com.example.speechnotes.action.CONTINUE_DRAFT"
    const val ACTION_CAPTURE_IMAGE = "com.example.speechnotes.action.CAPTURE_IMAGE"

    const val ID_START_DICTATION = "start_dictation"
    const val ID_NEW_NOTE = "new_note"
    const val ID_SEARCH_NOTES = "search_notes"
    const val ID_CONTINUE_DRAFT = "continue_draft"

    enum class Destination { DICTATION, NEW_NOTE, SEARCH_NOTES, CONTINUE_DRAFT, CAMERA }

    /** Unknown actions intentionally resolve to null; shortcut input never carries note content. */
    fun destination(intent: Intent?): Destination? = when (intent?.action) {
        ACTION_START_DICTATION -> Destination.DICTATION
        ACTION_NEW_NOTE -> Destination.NEW_NOTE
        ACTION_SEARCH_NOTES -> Destination.SEARCH_NOTES
        ACTION_CONTINUE_DRAFT -> Destination.CONTINUE_DRAFT
        ACTION_CAPTURE_IMAGE -> Destination.CAMERA
        else -> null
    }

    /**
     * Publish/remove the local draft shortcut when draft state changes. Call with false when the
     * draft is saved, discarded, or absent. Draft text and identifiers are never put in the intent.
     */
    fun setDraftShortcutAvailable(context: Context, available: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        if (!available) {
            manager.removeDynamicShortcuts(listOf(ID_CONTINUE_DRAFT))
            return
        }
        val shortcut = ShortcutInfo.Builder(context, ID_CONTINUE_DRAFT)
            .setShortLabel(context.getString(R.string.shortcut_draft_short))
            .setLongLabel(context.getString(R.string.shortcut_draft_long))
            .setIcon(Icon.createWithResource(context, R.drawable.ic_shortcut_note))
            .setIntent(activityIntent(context, ACTION_CONTINUE_DRAFT))
            .build()
        if (manager.dynamicShortcuts.any { it.id == ID_CONTINUE_DRAFT }) {
            manager.updateShortcuts(listOf(shortcut))
        } else {
            manager.addDynamicShortcuts(listOf(shortcut))
        }
    }

    /** Request a user-confirmed pinned shortcut on launchers that support it. */
    fun requestPinnedShortcut(context: Context, destination: Destination): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return false
        if (!manager.isRequestPinShortcutSupported) return false
        data class PinSpec(val id: String, val shortLabel: Int, val longLabel: Int, val icon: Int, val action: String)
        val spec = when (destination) {
            Destination.DICTATION -> PinSpec(
                "pinned_dictation", R.string.shortcut_pin_dictation, R.string.shortcut_dictation_long,
                R.drawable.ic_shortcut_dictation, ACTION_START_DICTATION,
            )
            Destination.NEW_NOTE -> PinSpec(
                "pinned_new_note", R.string.shortcut_pin_note, R.string.shortcut_note_long,
                R.drawable.ic_shortcut_note, ACTION_NEW_NOTE,
            )
            Destination.SEARCH_NOTES, Destination.CONTINUE_DRAFT, Destination.CAMERA -> return false
        }
        val shortcut = ShortcutInfo.Builder(context, spec.id)
            .setShortLabel(context.getString(spec.shortLabel))
            .setLongLabel(context.getString(spec.longLabel))
            .setIcon(Icon.createWithResource(context, spec.icon))
            .setIntent(activityIntent(context, spec.action))
            .build()
        return manager.requestPinShortcut(shortcut, null)
    }

    private fun activityIntent(context: Context, action: String) = Intent(context, MainActivity::class.java)
        .setAction(action)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
}
