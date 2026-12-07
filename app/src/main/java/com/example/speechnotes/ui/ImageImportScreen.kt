package com.example.speechnotes.ui

import android.content.ClipData
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.speechnotes.R
import com.example.speechnotes.entities.EntitySystemAction
import com.example.speechnotes.imageimport.ImageImportProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImageImportScreen(
    state: ImageImportUiState,
    ocrAvailable: Boolean,
    qwenAvailable: Boolean,
    onEntityAction: (EntitySystemAction) -> Unit,
    onRotate: () -> Unit,
    onApplyCrop: (ImageCropSelection, Int) -> Unit,
    onChooseAnother: () -> Unit,
    onRetryOcr: () -> Unit,
    onTextChange: (String) -> Unit,
    onImprovedTextChange: (String) -> Unit,
    onImprove: () -> Unit,
    onCancelImprove: () -> Unit,
    onAcceptImprovement: () -> Unit,
    onRestoreOriginal: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    onOpenModels: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var cropOpen by remember(state.uri) { mutableStateOf(false) }
    var preview by remember(state.uri, state.rotation, state.crop, state.cropSelection) { mutableStateOf<PreviewImage>(PreviewImage.Loading) }
    val context = LocalContext.current

    LaunchedEffect(state.uri, state.rotation, state.crop, state.cropSelection) {
        preview = PreviewImage.Loading
        preview = withContext(Dispatchers.IO) {
            runCatching { ImageImportProcessor.load(context.contentResolver, state.uri, state.rotation, ImageCrop.Original, null) }
                .fold(PreviewImage::Ready, { PreviewImage.Failed(it.message ?: "Не удалось открыть изображение") })
        }
    }
    BackHandler {
        if (cropOpen) cropOpen = false else onDismiss()
    }
    // Bitmaps shown via asImageBitmap() are never recycled manually: a pending RenderThread
    // frame may still reference them, and since API 26 the pixel data lives on the Java heap.

    val sourcePreview = (preview as? PreviewImage.Ready)?.bitmap
    if (cropOpen && sourcePreview != null) {
        ImageCropEditorScreen(
            sourceBitmap = sourcePreview,
            baseRotation = state.rotation,
            initialSelection = state.cropSelection,
            onCancel = { cropOpen = false },
            onAccept = { selection, rotation -> cropOpen = false; onApplyCrop(selection, rotation) },
        )
        return
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("Из изображения") },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(painterResource(R.drawable.ic_arrow_back_24), contentDescription = "Назад")
                    }
                },
            )
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Button(
                    onClick = onSave,
                    enabled = !state.recognizing && !state.improving && !state.recognizedText.isNullOrBlank(),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Text("Создать заметку")
                }
            }
        },
    ) { contentPadding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(contentPadding)
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (val image = preview) {
                    is PreviewImage.Ready -> Image(
                        bitmap = image.bitmap.asImageBitmap(),
                        contentDescription = "Выбранное фото",
                        modifier = Modifier.size(width = 92.dp, height = 112.dp),
                        contentScale = ContentScale.Crop,
                    )
                    is PreviewImage.Failed -> Box(Modifier.size(92.dp, 112.dp), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_image_24), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    PreviewImage.Loading -> Box(Modifier.size(92.dp, 112.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Фото", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            state.recognizing -> "Распознаём текст…"
                            state.error != null -> "Не удалось распознать"
                            state.recognizedText == null -> "Подготовка фото"
                            state.recognizedText.isBlank() -> "Текст на изображении не найден"
                            else -> "Распознавание завершено"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onRotate, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_rotate_left_24), contentDescription = "Повернуть фото")
                }
                IconButton(onClick = { cropOpen = true }, enabled = sourcePreview != null, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_crop_24), contentDescription = "Кадрировать фото")
                }
                IconButton(onClick = onChooseAnother, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_add_photo_alternate_24), contentDescription = "Выбрать другое фото")
                }
            }
            if (state.recognizing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (!ocrAvailable) {
                Text("Для распознавания нужен локальный OCR комплект.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onOpenModels) { Text("Открыть модели") }
            } else if (state.error != null) {
                Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onRetryOcr, enabled = !state.recognizing) { Text("Повторить распознавание") }
            } else if (state.recognizedText == null && !state.recognizing) {
                Text("Подготавливаем изображение к распознаванию…", style = MaterialTheme.typography.bodyMedium)
            } else if (state.recognizedText.isNullOrBlank() && !state.recognizing) {
                Text("Текст не найден. Попробуйте повернуть или кадрировать фото.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onRetryOcr) { Text("Распознать ещё раз") }
            }

            val recognized = state.recognizedText?.takeIf(String::isNotBlank)
            if (recognized != null) {
                // Contextual actions over the recognized text; QR payload joins it when found.
                val entities = rememberDetectedEntities(recognized)
                EntityContextBar(
                    text = recognized,
                    entities = entities,
                    noteId = null,
                    onSystemAction = onEntityAction,
                )
                ImportTextCard(
                    value = recognized,
                    onValueChange = onTextChange,
                    entitySpans = rememberEntitySpans(entities),
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
                if (state.originalRecognizedText != null && recognized != state.originalRecognizedText) {
                    TextButton(onClick = onRestoreOriginal) { Text("Вернуть OCR") }
                }
                if (state.improving) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        Text(state.improvementProgress?.let { "Улучшаем текст · ${it.completedChunks}/${it.totalChunks}" } ?: "Улучшаем текст")
                        TextButton(onClick = onCancelImprove) { Text("Отменить") }
                    }
                } else if (qwenAvailable) {
                    OutlinedButton(onClick = onImprove, enabled = recognized.isNotBlank()) { Text("Улучшить текст") }
                } else {
                    TextButton(onClick = onOpenModels) { Text("Загрузить Qwen для улучшения") }
                }
                state.improvementError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            } else {
                Spacer(Modifier.weight(1f))
            }

            state.improvedText?.let { improved ->
                Text("Вариант Qwen · исходный текст сохранён", style = MaterialTheme.typography.titleSmall)
                TextField(
                    value = improved,
                    onValueChange = onImprovedTextChange,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp),
                    placeholder = { Text("Предложение") },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        disabledIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    ),
                    shape = RoundedCornerShape(12.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onAcceptImprovement) { Text("Использовать вариант") }
                    OutlinedButton(onClick = onCancelImprove) { Text("Закрыть вариант") }
                }
            }
        }
    }
}

private sealed interface PreviewImage {
    data object Loading : PreviewImage
    data class Ready(val bitmap: Bitmap) : PreviewImage
    data class Failed(val message: String) : PreviewImage
}
