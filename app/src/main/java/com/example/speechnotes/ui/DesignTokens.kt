package com.example.speechnotes.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Shared layout and component tokens for the SpeechNotes Material 3 UI. */
object SpeechNotesDesignTokens {
    val spacing = Spacing(
        hairline = 1.dp,
        xSmall = 4.dp,
        small = 8.dp,
        medium = 12.dp,
        large = 16.dp,
        xLarge = 24.dp,
        xxLarge = 32.dp,
        screen = 16.dp,
        card = 16.dp,
        touchTarget = 48.dp,
    )

    val shapes = ShapeTokens(
        extraSmall = RoundedCornerShape(8.dp),
        small = RoundedCornerShape(12.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(20.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )

    val elevation = ElevationTokens(
        level0 = 0.dp,
        level1 = 1.dp,
        level2 = 3.dp,
        level3 = 6.dp,
        level4 = 8.dp,
        level5 = 12.dp,
    )

    val motion = MotionTokens(
        short = 150,
        standard = 250,
        expressive = 350,
    )

    val iconSize = IconSizeTokens(
        small = 16.dp,
        medium = 24.dp,
        large = 32.dp,
        touchTarget = 48.dp,
    )

    val componentState = ComponentStateTokens(
        disabledContentAlpha = 0.38f,
        pressedContainerAlpha = 0.12f,
        focusedOutlineAlpha = 1f,
        selectedContainerAlpha = 1f,
    )
}

data class Spacing(
    val hairline: Dp,
    val xSmall: Dp,
    val small: Dp,
    val medium: Dp,
    val large: Dp,
    val xLarge: Dp,
    val xxLarge: Dp,
    val screen: Dp,
    val card: Dp,
    val touchTarget: Dp,
)

data class ShapeTokens(
    val extraSmall: RoundedCornerShape,
    val small: RoundedCornerShape,
    val medium: RoundedCornerShape,
    val large: RoundedCornerShape,
    val extraLarge: RoundedCornerShape,
)

data class ElevationTokens(
    val level0: Dp,
    val level1: Dp,
    val level2: Dp,
    val level3: Dp,
    val level4: Dp,
    val level5: Dp,
)

data class MotionTokens(
    val short: Int,
    val standard: Int,
    val expressive: Int,
)

data class IconSizeTokens(
    val small: Dp,
    val medium: Dp,
    val large: Dp,
    val touchTarget: Dp,
)

data class ComponentStateTokens(
    val disabledContentAlpha: Float,
    val pressedContainerAlpha: Float,
    val focusedOutlineAlpha: Float,
    val selectedContainerAlpha: Float,
)
