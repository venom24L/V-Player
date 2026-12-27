package com.vplayer.feature.video

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Compact 24x24 monochrome stroke icons tailored for the standalone fullscreen video player.
 * Uses consistent 1.9 stroke weight and rounded caps/joins matching V-Player's visual language.
 */
internal object VideoControlIcons {

    val RotateScreen: ImageVector by lazy {
        ImageVector.Builder(
            name = "RotateScreen",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Tilted phone frame + gentle rotation arrow
                moveTo(8.5f, 4.5f)
                lineTo(15.5f, 4.5f)
                quadTo(17.5f, 4.5f, 17.5f, 6.5f)
                lineTo(17.5f, 17.5f)
                quadTo(17.5f, 19.5f, 15.5f, 19.5f)
                lineTo(8.5f, 19.5f)
                quadTo(6.5f, 19.5f, 6.5f, 17.5f)
                lineTo(6.5f, 6.5f)
                quadTo(6.5f, 4.5f, 8.5f, 4.5f)
                close()
                // Top-right curved arrow
                moveTo(19.5f, 9f)
                arcTo(8.5f, 8.5f, 0f, false, false, 16f, 2.8f)
                moveTo(20.5f, 6.2f)
                lineTo(19.5f, 9.2f)
                lineTo(16.7f, 8.1f)
            }
        }.build()
    }

    val AspectFit: ImageVector by lazy {
        ImageVector.Builder(
            name = "AspectFit",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Outer frame
                moveTo(4f, 6.5f)
                lineTo(20f, 6.5f)
                lineTo(20f, 17.5f)
                lineTo(4f, 17.5f)
                close()
                // Inner fitted rectangle
                moveTo(8f, 9.5f)
                lineTo(16f, 9.5f)
                lineTo(16f, 14.5f)
                lineTo(8f, 14.5f)
                close()
            }
        }.build()
    }

    val AspectFill: ImageVector by lazy {
        ImageVector.Builder(
            name = "AspectFill",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Four outward corner brackets
                moveTo(4f, 9f)
                lineTo(4f, 5.5f)
                lineTo(8f, 5.5f)
                moveTo(16f, 5.5f)
                lineTo(20f, 5.5f)
                lineTo(20f, 9f)
                moveTo(20f, 15f)
                lineTo(20f, 18.5f)
                lineTo(16f, 18.5f)
                moveTo(8f, 18.5f)
                lineTo(4f, 18.5f)
                lineTo(4f, 15f)
            }
        }.build()
    }

    val LockOpen: ImageVector by lazy {
        ImageVector.Builder(
            name = "LockOpen",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Body
                moveTo(6.5f, 11f)
                lineTo(17.5f, 11f)
                quadTo(19f, 11f, 19f, 12.5f)
                lineTo(19f, 19f)
                quadTo(19f, 20.5f, 17.5f, 20.5f)
                lineTo(6.5f, 20.5f)
                quadTo(5f, 20.5f, 5f, 19f)
                lineTo(5f, 12.5f)
                quadTo(5f, 11f, 6.5f, 11f)
                close()
                // Open shackle
                moveTo(8.5f, 11f)
                lineTo(8.5f, 7.5f)
                arcTo(3.5f, 3.5f, 0f, false, true, 15.2f, 6f)
            }
        }.build()
    }

    val Replay10: ImageVector by lazy {
        ImageVector.Builder(
            name = "Replay10",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Counter-clockwise arc
                moveTo(12f, 5f)
                arcTo(7.5f, 7.5f, 0f, true, true, 4.8f, 14.5f)
                moveTo(12f, 5f)
                lineTo(8.5f, 5f)
                moveTo(12f, 5f)
                lineTo(10f, 2.5f)
                moveTo(12f, 5f)
                lineTo(10f, 7.5f)
            }
        }.build()
    }

    val Forward10: ImageVector by lazy {
        ImageVector.Builder(
            name = "Forward10",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Clockwise arc
                moveTo(12f, 5f)
                arcTo(7.5f, 7.5f, 0f, true, false, 19.2f, 14.5f)
                moveTo(12f, 5f)
                lineTo(15.5f, 5f)
                moveTo(12f, 5f)
                lineTo(14f, 2.5f)
                moveTo(12f, 5f)
                lineTo(14f, 7.5f)
            }
        }.build()
    }
}
