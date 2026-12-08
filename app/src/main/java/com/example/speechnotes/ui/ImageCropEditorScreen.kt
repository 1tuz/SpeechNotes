package com.example.speechnotes.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.speechnotes.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun ImageCropEditorScreen(
    sourceBitmap: Bitmap,
    baseRotation: Int,
    initialSelection: ImageCropSelection?,
    onCancel: () -> Unit,
    onAccept: (ImageCropSelection, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var rotationDelta by remember(sourceBitmap) { mutableStateOf(0) }
    var selection by remember(sourceBitmap) { mutableStateOf(initialSelection ?: FULL_SELECTION) }
    var preview by remember(sourceBitmap) { mutableStateOf<CropPreview>(CropPreview.Ready(sourceBitmap)) }
    val currentSelection = rememberUpdatedState(selection)
    val onSelectionChanged = rememberUpdatedState<(ImageCropSelection) -> Unit>({ selection = it })

    LaunchedEffect(sourceBitmap, rotationDelta) {
        preview = CropPreview.Loading
        preview = withContext(Dispatchers.IO) {
            runCatching {
                if (rotationDelta == 0) sourceBitmap else Bitmap.createBitmap(
                    sourceBitmap, 0, 0, sourceBitmap.width, sourceBitmap.height,
                    Matrix().apply { postRotate(rotationDelta.toFloat()) }, true,
                )
            }.fold(CropPreview::Ready, { CropPreview.Failed(it.message ?: context.getString(R.string.image_rotate_failed)) })
        }
    }
    BackHandler(onBack = onCancel)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.crop_title)) },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(painterResource(R.drawable.ic_close_24), contentDescription = stringResource(R.string.crop_cancel_cd))
                    }
                },
                actions = {
                    IconButton(onClick = {
                        rotationDelta = (rotationDelta + 90) % 360
                        selection = FULL_SELECTION
                    }) {
                        Icon(painterResource(R.drawable.ic_rotate_left_24), contentDescription = stringResource(R.string.image_import_rotate_cd))
                    }
                    IconButton(onClick = { rotationDelta = 0; selection = FULL_SELECTION }) {
                        Icon(painterResource(R.drawable.ic_refresh_24), contentDescription = stringResource(R.string.crop_reset))
                    }
                    IconButton(onClick = { onAccept(selection, (baseRotation + rotationDelta) % 360) }) {
                        Icon(painterResource(R.drawable.ic_check_24), contentDescription = stringResource(R.string.crop_apply))
                    }
                },
            )
        },
    ) { insets ->
        Box(
            modifier = Modifier.fillMaxSize().padding(insets).padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            when (val image = preview) {
                is CropPreview.Ready -> {
                    val aspect = image.bitmap.width.toFloat() / image.bitmap.height.coerceAtLeast(1)
                    val scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = .64f)
                    Image(
                        bitmap = image.bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.crop_photo_cd),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                    Canvas(
                        Modifier.fillMaxSize().pointerInput(image.bitmap, rotationDelta) {
                            var target: CropDragTarget? = null
                            var dragOrigin: ImageCropSelection? = null
                            detectDragGestures(
                                onDragStart = { point ->
                                    val bounds = fittedImageBounds(size.width.toFloat(), size.height.toFloat(), aspect)
                                    if (point.x in bounds.left..bounds.right && point.y in bounds.top..bounds.bottom) {
                                        val x = ((point.x - bounds.left) / bounds.width).coerceIn(0f, 1f)
                                        val y = ((point.y - bounds.top) / bounds.height).coerceIn(0f, 1f)
                                        val initial = currentSelection.value
                                        target = chooseDragTarget(x, y, initial)
                                        dragOrigin = initial
                                    }
                                },
                                onDrag = { change, delta ->
                                    val chosen = target ?: return@detectDragGestures
                                    val origin = dragOrigin ?: return@detectDragGestures
                                    val bounds = fittedImageBounds(size.width.toFloat(), size.height.toFloat(), aspect)
                                    val next = resizeSelection(
                                        origin,
                                        chosen,
                                        delta.x / bounds.width,
                                        delta.y / bounds.height,
                                    )
                                    onSelectionChanged.value(next)
                                    dragOrigin = next
                                    change.consume()
                                },
                                onDragEnd = { target = null; dragOrigin = null },
                                onDragCancel = { target = null; dragOrigin = null },
                            )
                        },
                    ) {
                        val bounds = fittedImageBounds(size.width, size.height, aspect)
                        val rect = selection.toRect(bounds)
                        val overlay = Path().apply {
                            fillType = PathFillType.EvenOdd
                            addRect(bounds)
                            addRect(rect)
                        }
                        drawPath(overlay, scrimColor)
                        // Double stroke: a translucent dark halo keeps the white line visible on
                        // bright photos (paper receipts) and in dark corners alike.
                        val lineColor = Color.White
                        val haloColor = Color.Black.copy(alpha = 0.55f)
                        val lineWidth = 2.dp.toPx()
                        val haloWidth = lineWidth * 2.4f
                        drawRect(haloColor, rect.topLeft, rect.size, style = androidx.compose.ui.graphics.drawscope.Stroke(width = haloWidth))
                        drawRect(lineColor, rect.topLeft, rect.size, style = androidx.compose.ui.graphics.drawscope.Stroke(width = lineWidth))
                        val cornerLength = 24.dp.toPx()
                        val cornerWidth = 5.dp.toPx()
                        listOf(
                            Offset(rect.left, rect.top) to Offset(1f, 1f),
                            Offset(rect.right, rect.top) to Offset(-1f, 1f),
                            Offset(rect.left, rect.bottom) to Offset(1f, -1f),
                            Offset(rect.right, rect.bottom) to Offset(-1f, -1f),
                        ).forEach { (point, direction) ->
                            drawLine(haloColor, point, Offset(point.x + direction.x * cornerLength, point.y), cornerWidth * 1.8f)
                            drawLine(haloColor, point, Offset(point.x, point.y + direction.y * cornerLength), cornerWidth * 1.8f)
                            drawLine(lineColor, point, Offset(point.x + direction.x * cornerLength, point.y), cornerWidth)
                            drawLine(lineColor, point, Offset(point.x, point.y + direction.y * cornerLength), cornerWidth)
                        }
                    }
                }
                is CropPreview.Failed -> Text(image.message, color = MaterialTheme.colorScheme.error)
                CropPreview.Loading -> androidx.compose.material3.CircularProgressIndicator()
            }
        }
    }
}

private sealed interface CropPreview {
    data object Loading : CropPreview
    data class Ready(val bitmap: Bitmap) : CropPreview
    data class Failed(val message: String) : CropPreview
}

private enum class CropDragTarget { LEFT, TOP, RIGHT, BOTTOM, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, MOVE }

private val FULL_SELECTION = ImageCropSelection(0f, 0f, 1f, 1f)

private fun chooseDragTarget(x: Float, y: Float, rect: ImageCropSelection): CropDragTarget {
    val hit = .075f
    val nearLeft = abs(x - rect.left) < hit
    val nearRight = abs(x - rect.right) < hit
    val nearTop = abs(y - rect.top) < hit
    val nearBottom = abs(y - rect.bottom) < hit
    if (nearLeft && nearTop) return CropDragTarget.TOP_LEFT
    if (nearRight && nearTop) return CropDragTarget.TOP_RIGHT
    if (nearLeft && nearBottom) return CropDragTarget.BOTTOM_LEFT
    if (nearRight && nearBottom) return CropDragTarget.BOTTOM_RIGHT
    if (x in rect.left..rect.right && y in rect.top..rect.bottom) {
        val distances = listOf(
            CropDragTarget.LEFT to abs(x - rect.left),
            CropDragTarget.TOP to abs(y - rect.top),
            CropDragTarget.RIGHT to abs(x - rect.right),
            CropDragTarget.BOTTOM to abs(y - rect.bottom),
        )
        return distances.minBy { it.second }.takeIf { it.second < hit * 1.5f }?.first ?: CropDragTarget.MOVE
    }
    return when {
        x < (rect.left + rect.right) / 2 && y < (rect.top + rect.bottom) / 2 -> CropDragTarget.TOP_LEFT
        x >= (rect.left + rect.right) / 2 && y < (rect.top + rect.bottom) / 2 -> CropDragTarget.TOP_RIGHT
        x < (rect.left + rect.right) / 2 -> CropDragTarget.BOTTOM_LEFT
        else -> CropDragTarget.BOTTOM_RIGHT
    }
}

private fun resizeSelection(
    source: ImageCropSelection,
    target: CropDragTarget,
    dx: Float,
    dy: Float,
): ImageCropSelection {
    val minSize = .04f
    var left = source.left
    var top = source.top
    var right = source.right
    var bottom = source.bottom
    when (target) {
        CropDragTarget.LEFT, CropDragTarget.TOP_LEFT, CropDragTarget.BOTTOM_LEFT -> left = (left + dx).coerceIn(0f, right - minSize)
        else -> Unit
    }
    when (target) {
        CropDragTarget.RIGHT, CropDragTarget.TOP_RIGHT, CropDragTarget.BOTTOM_RIGHT -> right = (right + dx).coerceIn(left + minSize, 1f)
        else -> Unit
    }
    when (target) {
        CropDragTarget.TOP, CropDragTarget.TOP_LEFT, CropDragTarget.TOP_RIGHT -> top = (top + dy).coerceIn(0f, bottom - minSize)
        else -> Unit
    }
    when (target) {
        CropDragTarget.BOTTOM, CropDragTarget.BOTTOM_LEFT, CropDragTarget.BOTTOM_RIGHT -> bottom = (bottom + dy).coerceIn(top + minSize, 1f)
        else -> Unit
    }
    if (target == CropDragTarget.MOVE) {
        val width = right - left
        val height = bottom - top
        left = (left + dx).coerceIn(0f, 1f - width)
        top = (top + dy).coerceIn(0f, 1f - height)
        right = left + width
        bottom = top + height
    }
    return ImageCropSelection(left, top, right, bottom)
}

private fun ImageCropSelection.toRect(bounds: androidx.compose.ui.geometry.Rect) = androidx.compose.ui.geometry.Rect(
    bounds.left + bounds.width * left,
    bounds.top + bounds.height * top,
    bounds.left + bounds.width * right,
    bounds.top + bounds.height * bottom,
)

private fun fittedImageBounds(width: Float, height: Float, aspect: Float): androidx.compose.ui.geometry.Rect {
    val containerAspect = width / height.coerceAtLeast(1f)
    val drawWidth: Float
    val drawHeight: Float
    if (containerAspect > aspect) {
        drawHeight = height
        drawWidth = height * aspect
    } else {
        drawWidth = width
        drawHeight = width / aspect
    }
    val left = (width - drawWidth) / 2f
    val top = (height - drawHeight) / 2f
    return androidx.compose.ui.geometry.Rect(left, top, left + drawWidth, top + drawHeight)
}
