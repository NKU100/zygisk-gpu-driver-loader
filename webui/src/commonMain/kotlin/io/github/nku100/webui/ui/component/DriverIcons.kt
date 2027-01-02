package io.github.nku100.webui.ui.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

internal object DriverIcons {
    private val ink = SolidColor(Color.Black)

    val GpuModel = icon("GpuModel") {
        outline(1.7f) {
            roundedSquare(4.75f, 4.75f, 14.5f, 3.65f)
            for (pin in floatArrayOf(9.2f, 14.8f)) {
                moveTo(pin, 2.95f)
                verticalLineTo(4.65f)
                moveTo(pin, 19.35f)
                verticalLineTo(21.05f)
                moveTo(2.95f, pin)
                horizontalLineTo(4.65f)
                moveTo(19.35f, pin)
                horizontalLineTo(21.05f)
            }
        }
        path(fill = ink) { roundedSquare(9.52f, 9.52f, 4.96f, 1.18f) }
    }

    val SystemDriver = icon("SystemDriver") {
        outline(1.78f) {
            moveTo(10.77f, 3.6f)
            quadTo(12f, 2.83f, 13.23f, 3.6f)
            lineTo(20.28f, 8.04f)
            quadTo(21.76f, 9f, 20.28f, 9.96f)
            lineTo(13.23f, 14.4f)
            quadTo(12f, 15.17f, 10.77f, 14.4f)
            lineTo(3.72f, 9.96f)
            quadTo(2.24f, 9f, 3.72f, 8.04f)
            close()
            moveTo(3.18f, 14.78f)
            lineTo(10.72f, 19.61f)
            quadTo(12f, 20.43f, 13.28f, 19.61f)
            lineTo(20.82f, 14.78f)
        }
    }

    val VulkanApi = icon("VulkanApi") {
        // The SVG paths use a 5000-unit, bottom-up grid. Center the mark in a 20dp square.
        val scale = 20f / 5000f
        group(scaleX = scale, scaleY = -scale, translationX = 2f, translationY = 22f) {
            addPath(pathData = addPathNodes(VULKAN_LOGO_PATH), fill = ink)
        }
    }

    val SelectApps = icon("SelectApps") {
        outline(1.65f) {
            roundedSquare(3.25f, 3.25f, 6.55f, 2f)
            roundedSquare(14.15f, 3.25f, 6.55f, 2f)
            roundedSquare(3.25f, 14.15f, 6.55f, 2f)
        }
        outline(1.95f) {
            moveTo(13.55f, 17.94f)
            lineTo(16.39f, 20.65f)
            lineTo(21.62f, 14.86f)
        }
    }

    private fun icon(name: String, draw: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(draw).build()

    private fun ImageVector.Builder.outline(width: Float, draw: PathBuilder.() -> Unit) {
        path(
            stroke = ink,
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = draw,
        )
    }

    private fun PathBuilder.roundedSquare(left: Float, top: Float, size: Float, radius: Float) {
        val right = left + size
        val bottom = top + size
        moveTo(left + radius, top)
        horizontalLineTo(right - radius)
        arcTo(radius, radius, 0f, false, true, right, top + radius)
        verticalLineTo(bottom - radius)
        arcTo(radius, radius, 0f, false, true, right - radius, bottom)
        horizontalLineTo(left + radius)
        arcTo(radius, radius, 0f, false, true, left, bottom - radius)
        verticalLineTo(top + radius)
        arcTo(radius, radius, 0f, false, true, left + radius, top)
        close()
    }
}
