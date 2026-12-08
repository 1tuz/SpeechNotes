package com.example.speechnotes.ui

import android.content.ClipData
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.dp
import com.example.speechnotes.R

/**
 * Shared result block of both import screens (audio and image), visually matching the dictation
 * transcript container: a rounded tonal card with the "Текст заметки" header and the copy action
 * in its top-right corner (enabled only while there is text), and a frameless, scrollable editor
 * that takes all the remaining height. The caller supplies a weighted modifier. [entitySpans]
 * highlights recognized content without changing the text itself.
 */
@Composable
internal fun ImportTextCard(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** Null resolves to the localized default at render time (defaults cannot call stringResource). */
    title: String? = null,
    entitySpans: List<Pair<IntRange, SpanStyle>> = emptyList(),
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val resolvedTitle = title ?: stringResource(R.string.import_text_card_title)
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surfaceContainer),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(resolvedTitle, style = MaterialTheme.typography.titleSmall, color = scheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = {
                    val clip = ClipData.newPlainText(resolvedTitle, value)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        // Imported transcripts are private speech or OCR output.
                        clip.description.extras = android.os.PersistableBundle().apply {
                            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                    }
                    context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(clip)
                },
                enabled = value.isNotBlank(),
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_content_copy_24),
                    contentDescription = stringResource(R.string.transcript_copy_cd),
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(bottom = 8.dp),
            visualTransformation = if (entitySpans.isEmpty()) androidx.compose.ui.text.input.VisualTransformation.None
            else EntityHighlightTransformation(entitySpans),
            placeholder = { Text(stringResource(R.string.import_text_hint), color = scheme.onSurfaceVariant) },
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
        )
    }
}
