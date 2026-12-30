package io.github.nku100.webui.ui.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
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

// Material 的 Memory 没有 Miuix Symbol 的字重参数，细描边在底部栏里会显得比相邻实心符号单薄。
private val DriversIcon: ImageVector = run {
    val source = Icons.Rounded.Memory
    val stroke = SolidColor(Color.Black)
    ImageVector.Builder(
        name = "DriversIcon",
        defaultWidth = source.defaultWidth,
        defaultHeight = source.defaultHeight,
        viewportWidth = source.viewportWidth,
        viewportHeight = source.viewportHeight,
    ).apply {
        source.root.filterIsInstance<VectorPath>().forEach { path ->
            addPath(
                pathData = path.pathData,
                pathFillType = path.pathFillType,
                name = path.name,
                fill = path.fill,
                fillAlpha = path.fillAlpha,
                stroke = stroke,
                strokeAlpha = 1f,
                strokeLineWidth = 0.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                strokeLineMiter = path.strokeLineMiter,
                trimPathStart = path.trimPathStart,
                trimPathEnd = path.trimPathEnd,
                trimPathOffset = path.trimPathOffset,
            )
        }
    }.build()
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
