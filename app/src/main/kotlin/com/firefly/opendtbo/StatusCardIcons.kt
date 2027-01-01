package com.firefly.opendtbo

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * KernelSU HomeMiuix 所用四枚 Material Rounded 状态卡图标的内联矢量。
 * 只保留这四枚 pathData，避免引入 ~32MB 的 material-icons-extended 全量图标库。
 * 路径数据取自 androidx.compose.material.icons.rounded（24x24、标准 Material 视口）。
 */
internal object StatusCardIcons {
    val CheckCircleOutline: ImageVector = ksuRounded(
        "Rounded.CheckCircleOutline",
        "M 12 2 C 6.48 2 2 6.48 2 12 s 4.48 10 10 10 s 10 -4.48 10 -10 S 17.52 2 12 2 Z " +
            "M 12 20 c -4.41 0 -8 -3.59 -8 -8 s 3.59 -8 8 -8 s 8 3.59 8 8 s -3.59 8 -8 8 Z " +
            "M 15.88 8.29 L 10 14.17 c -0.39 -0.39 -1.02 -0.39 -1.41 0 c -0.39 0.39 -0.39 1.02 0 1.41 " +
            "c 0.39 0.39 1.02 0.39 1.41 0 L 17.3 9.7 c 0.39 -0.39 0.39 -1.02 0 -1.41 " +
            "c -0.39 -0.39 -1.03 -0.39 -1.42 0 Z",
    )

    val ErrorOutline: ImageVector = ksuRounded(
        "Rounded.ErrorOutline",
        "M 12 7 c 0.55 0 1 0.45 1 1 v 4 c 0 0.55 -0.45 1 -1 1 s -1 -0.45 -1 -1 L 11 8 " +
            "c 0 -0.55 0.45 -1 1 -1 Z " +
            "M 11.99 2 C 6.47 2 2 6.48 2 12 s 4.47 10 9.99 10 C 17.52 22 22 17.52 22 12 " +
            "S 17.52 2 11.99 2 Z " +
            "M 12 20 c -4.42 0 -8 -3.58 -8 -8 s 3.58 -8 8 -8 s 8 3.58 8 8 s -3.58 8 -8 8 Z " +
            "M 13 17 h -2 v -2 h 2 v 2 Z",
    )

    val Refresh: ImageVector = ksuRounded(
        "Rounded.Refresh",
        "M 17.65 6.35 c -1.63 -1.63 -3.94 -2.57 -6.48 -2.31 c -3.67 0.37 -6.69 3.35 -7.1 7.02 " +
            "C 3.52 15.91 7.27 20 12 20 c 3.19 0 5.93 -1.87 7.21 -4.56 c 0.32 -0.67 -0.16 -1.44 -0.9 -1.44 " +
            "c -0.37 0 -0.72 0.2 -0.88 0.53 c -1.13 2.43 -3.84 3.97 -6.8 3.31 c -2.22 -0.49 -4.01 -2.3 -4.48 -4.52 " +
            "C 5.31 9.44 8.26 6 12 6 c 1.66 0 3.14 0.69 4.22 1.78 c -0.63 0.63 -0.19 1.71 0.7 1.71 H 19 " +
            "c 0.55 0 1 -0.45 1 -1 V 6.41 c 0 -0.89 -1.08 -1.34 -1.71 -0.71 Z",
    )

    val RocketLaunch: ImageVector = ksuRounded(
        "Rounded.RocketLaunch",
        "M 9.19 6.35 c -2.04 2.29 -3.44 5.58 -3.57 5.89 c -0.65 -0.28 -0.81 -1.13 -0.31 -1.63 " +
            "c 0.47 -0.47 1.15 -0.68 1.81 -0.55 L 9.19 6.35 L 9.19 6.35 Z " +
            "M 10.68 16.51 c 0.3 0.3 0.74 0.38 1.12 0.2 c 1.16 -0.54 3.65 -1.81 5.26 -3.42 " +
            "c 4.59 -4.59 4.63 -8.33 4.36 -9.93 c -0.07 -0.4 -0.39 -0.72 -0.79 -0.79 " +
            "c -1.6 -0.27 -5.34 -0.23 -9.93 4.36 c -1.61 1.61 -2.87 4.1 -3.42 5.26 " +
            "c -0.18 0.38 -0.09 0.83 0.2 1.12 L 10.68 16.51 Z " +
            "M 17.65 14.81 c -2.29 2.04 -5.58 3.44 -5.89 3.57 c 0.28 0.65 1.13 0.81 1.63 0.31 " +
            "c 0.47 -0.47 0.68 -1.15 0.55 -1.81 L 17.65 14.81 L 17.65 14.81 Z " +
            "M 8.94 17.41 c 0.2 1.06 -0.15 2.04 -0.82 2.71 c -0.77 0.77 -3.16 1.34 -4.71 1.64 " +
            "c -0.69 0.13 -1.3 -0.48 -1.17 -1.17 c 0.3 -1.55 0.86 -3.94 1.64 -4.71 " +
            "c 0.67 -0.67 1.65 -1.02 2.71 -0.82 C 7.76 15.28 8.72 16.24 8.94 17.41 Z " +
            "M 13 9 c 0 -1.1 0.9 -2 2 -2 s 2 0.9 2 2 s -0.9 2 -2 2 S 13 10.1 13 9 Z",
    )

    private fun ksuRounded(name: String, pathData: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            PathParser().parsePathString(pathData).toNodes(),
            fill = SolidColor(Color.Black),
        ).build()
}
