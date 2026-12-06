package com.example.speechnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The two house palettes first, then every other palette in declaration order. */
internal val palettePickerOrder: List<SpeechNotesPalette> = listOf(SpeechNotesPalette.Metal, SpeechNotesPalette.Graphite) +
    SpeechNotesPalette.entries.filter { it != SpeechNotesPalette.Metal && it != SpeechNotesPalette.Graphite }

/** "reham-graphite" -> "Reham Graphite". */
internal val SpeechNotesPalette.displayName: String
    get() = id.split('-').joinToString(" ") { word -> word.replaceFirstChar { it.titlecase() } }

/** Light and dark miniature of one palette, drawn from its real tokens. */
@Composable
internal fun PaletteMiniature(palette: SpeechNotesPalette) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        listOf(palette.light, palette.dark).forEach { colors ->
            Column(
                Modifier.width(30.dp).height(42.dp).clip(RoundedCornerShape(6.dp)).background(colors.background).padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Box(Modifier.width(10.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(colors.accent))
                Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(colors.text.copy(alpha = 0.75f)))
                Box(Modifier.fillMaxWidth(0.65f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(colors.text.copy(alpha = 0.4f)))
                Box(Modifier.fillMaxWidth(0.85f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(colors.text.copy(alpha = 0.4f)))
            }
        }
    }
}

@Composable
private fun PaletteTile(
    palette: SpeechNotesPalette,
    isSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .clip(shape)
            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent, shape)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = palette.displayName; selected = isSelected }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PaletteMiniature(palette)
        Text(
            palette.displayName,
            style = MaterialTheme.typography.labelSmall,
            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** Single-row palette choice for compact surfaces such as the onboarding dialog. */
@Composable
internal fun PaletteStrip(selected: SpeechNotesPalette, onSelect: (SpeechNotesPalette) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = palettePickerOrder.indexOf(selected).coerceAtLeast(0))
    LazyRow(
        modifier,
        state = state,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 1.dp),
    ) {
        items(palettePickerOrder, key = { it.id }) { palette ->
            PaletteTile(palette, isSelected = palette == selected, enabled = enabled, onClick = { onSelect(palette) }, modifier = Modifier.width(78.dp))
        }
    }
}

/** Full palette choice for the settings screen. */
@Composable
internal fun PaletteGrid(selected: SpeechNotesPalette, onSelect: (SpeechNotesPalette) -> Unit, modifier: Modifier = Modifier) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 88.dp),
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
    ) {
        gridItems(palettePickerOrder, key = { it.id }) { palette ->
            PaletteTile(palette, isSelected = palette == selected, enabled = true, onClick = { onSelect(palette) }, modifier = Modifier.fillMaxWidth())
        }
    }
}
