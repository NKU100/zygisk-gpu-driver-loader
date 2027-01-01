package io.github.nku100.webui.ui.screen

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import io.github.nku100.webui.generated.resources.Res
import io.github.nku100.webui.generated.resources.tab_apps
import io.github.nku100.webui.generated.resources.tab_drivers
import io.github.nku100.webui.generated.resources.tab_home
import io.github.nku100.webui.generated.resources.tab_settings
import org.jetbrains.compose.resources.StringResource
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AppSettings
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.OuterScreenApps
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.toImageVector

private val DriversIcon = ImageVector.Builder(
    name = "DriversIcon",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    val ink = SolidColor(Color.Black)
    path(stroke = ink, strokeLineWidth = 2.5f, strokeLineCap = StrokeCap.Round) {
        for (pin in floatArrayOf(9.75f, 14.25f)) {
            moveTo(pin, 3.5f)
            verticalLineTo(5f)
            moveTo(pin, 20.5f)
            verticalLineTo(19f)
            moveTo(3.5f, pin)
            horizontalLineTo(5f)
            moveTo(20.5f, pin)
            horizontalLineTo(19f)
        }
    }
    // 独立控制内外轮廓，避免加粗边框时挤窄芯片中心的留白。
    path(fill = ink, pathFillType = PathFillType.EvenOdd) {
        chipSquare(15.5f, 3.5f)
        chipSquare(10.5f, 1.75f)
        chipSquare(6.5f, 1.5f)
        chipSquare(2.5f, 0.625f)
    }
}.build()

private fun PathBuilder.chipSquare(size: Float, radius: Float) {
    val start = 12f - size / 2
    val end = 12f + size / 2
    moveTo(start + radius, start)
    horizontalLineTo(end - radius)
    quadTo(end, start, end, start + radius)
    verticalLineTo(end - radius)
    quadTo(end, end, end - radius, end)
    horizontalLineTo(start + radius)
    quadTo(start, end, start, end - radius)
    verticalLineTo(start + radius)
    quadTo(start, start, start + radius, start)
    close()
}

enum class BottomTab(val labelRes: StringResource, val icon: ImageVector) {
    HOME(Res.string.tab_home, MiuixIcons.Symbol.HomeScreen.toImageVector()),
    APPS(
        Res.string.tab_apps,
        MiuixIcons.Symbol.OuterScreenApps.toImageVector(weight = SymbolWeights.Max),
    ),
    DRIVERS(
        Res.string.tab_drivers,
        DriversIcon,
    ),
    SETTINGS(Res.string.tab_settings, MiuixIcons.Symbol.AppSettings.toImageVector()),
}
