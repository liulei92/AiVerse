package com.aiverse.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Feather 缺少的补充图标，路径取自 Lucide（ISC License，部分图标衍生自 Feather / MIT）。
 * 由 [featherIcon] 按同样的 kebab-case 名称注册，主题包可通过 glyphs 覆盖。
 */
object LucideIcons {
    val Pin: ImageVector = strokeIcon(
        "Pin",
        "M12 17v5",
        "M9 10.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H8a2 2 0 0 0 0 4 1 1 0 0 1 1 1z"
    )

    val PinOff: ImageVector = strokeIcon(
        "PinOff",
        "M12 17v5",
        "M15 9.34V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H7.89",
        "m2 2 20 20",
        "M9 9v1.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h11"
    )

    val Sparkles: ImageVector = strokeIcon(
        "Sparkles",
        "M11.017 2.814a1 1 0 0 1 1.966 0l1.051 5.558a2 2 0 0 0 1.594 1.594l5.558 1.051a1 1 0 0 1 0 1.966l-5.558 1.051a2 2 0 0 0-1.594 1.594l-1.051 5.558a1 1 0 0 1-1.966 0l-1.051-5.558a2 2 0 0 0-1.594-1.594l-5.558-1.051a1 1 0 0 1 0-1.966l5.558-1.051a2 2 0 0 0 1.594-1.594z",
        "M20 2v4",
        "M22 4h-4",
        "M2 20a2 2 0 1 0 4 0a2 2 0 1 0 -4 0"
    )

    val BadgeCheck: ImageVector = strokeIcon(
        "BadgeCheck",
        "M3.85 8.62a4 4 0 0 1 4.78-4.77 4 4 0 0 1 6.74 0 4 4 0 0 1 4.78 4.78 4 4 0 0 1 0 6.74 4 4 0 0 1-4.77 4.78 4 4 0 0 1-6.75 0 4 4 0 0 1-4.78-4.77 4 4 0 0 1 0-6.76",
        "m16 9-5.5 5.5L8 12"
    )

    val Atom: ImageVector = strokeIcon(
        "Atom",
        "M11 12a1 1 0 1 0 2 0a1 1 0 1 0 -2 0",
        "M20.2 20.2c2.04-2.03.02-7.36-4.5-11.9-4.54-4.52-9.87-6.54-11.9-4.5-2.04 2.03-.02 7.36 4.5 11.9 4.54 4.52 9.87 6.54 11.9 4.5",
        "M15.7 15.7c4.52-4.54 6.54-9.87 4.5-11.9-2.03-2.04-7.36-.02-11.9 4.5-4.52 4.54-6.54 9.87-4.5 11.9 2.03 2.04 7.36.02 11.9-4.5"
    )

    val ClipboardPaste: ImageVector = strokeIcon(
        "ClipboardPaste",
        "M12 14h8",
        "M16 4h2a2 2 0 0 1 2 2v2.37",
        "m17 17 3-3-3-3",
        "M8 4H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-.37",
        "M9 2h6a1 1 0 0 1 1 1v2a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1z"
    )

    val Lightbulb: ImageVector = strokeIcon(
        "Lightbulb",
        "M15 14c.2-1 .7-1.7 1.5-2.5 1-.9 1.5-2.2 1.5-3.5A6 6 0 0 0 6 8c0 1 .2 2.2 1.5 3.5.7.7 1.3 1.5 1.5 2.5",
        "M9 18h6",
        "M10 22h4"
    )

    val Megaphone: ImageVector = strokeIcon(
        "Megaphone",
        "M11 6a13 13 0 0 0 8.4-2.8A1 1 0 0 1 21 4v12a1 1 0 0 1-1.6.8A13 13 0 0 0 11 14H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2z",
        "M6 14a12 12 0 0 0 2.4 7.2 2 2 0 0 0 3.2-2.4A8 8 0 0 1 10 14",
        "M8 6v8"
    )

    val OctagonAlert: ImageVector = strokeIcon(
        "OctagonAlert",
        "M12 16h0.01",
        "M12 8v4",
        "M15.312 2a2 2 0 0 1 1.414.586l4.688 4.688A2 2 0 0 1 22 8.688v6.624a2 2 0 0 1-.586 1.414l-4.688 4.688a2 2 0 0 1-1.414.586H8.688a2 2 0 0 1-1.414-.586l-4.688-4.688A2 2 0 0 1 2 15.312V8.688a2 2 0 0 1 .586-1.414l4.688-4.688A2 2 0 0 1 8.688 2z"
    )

    val Construction: ImageVector = strokeIcon(
        "Construction",
        "M3 6h18a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1z",
        "M17 14v7",
        "M7 14v7",
        "M17 3v3",
        "M7 3v3",
        "M10 14 2.3 6.3",
        "m14 6 7.7 7.7",
        "m8 6 8 8"
    )

    val WandSparkles: ImageVector = strokeIcon(
        "WandSparkles",
        "m21.64 3.64-1.28-1.28a1.21 1.21 0 0 0-1.72 0L2.36 18.64a1.21 1.21 0 0 0 0 1.72l1.28 1.28a1.21 1.21 0 0 0 1.72 0L21.64 5.36a1.21 1.21 0 0 0 0-1.72Z",
        "m14 7 3 3",
        "M5 6v4",
        "M19 14v4",
        "M10 2v2",
        "M7 8H3",
        "M21 16h-4",
        "M11 3H9"
    )

    private fun strokeIcon(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            paths.forEach { d ->
                addPath(
                    pathData = addPathNodes(d),
                    fill = null,
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                )
            }
        }.build()
}

/** 归一化后的图标名查 Lucide 补充图形；未知名称返回 null。 */
internal fun lucideIcon(name: String): ImageVector? = when (name) {
    "pin" -> LucideIcons.Pin
    "pin-off" -> LucideIcons.PinOff
    "sparkles" -> LucideIcons.Sparkles
    "wand-sparkles" -> LucideIcons.WandSparkles
    "badge-check" -> LucideIcons.BadgeCheck
    "atom" -> LucideIcons.Atom
    "clipboard-paste" -> LucideIcons.ClipboardPaste
    "lightbulb" -> LucideIcons.Lightbulb
    "megaphone" -> LucideIcons.Megaphone
    "octagon-alert" -> LucideIcons.OctagonAlert
    "construction" -> LucideIcons.Construction
    else -> null
}