package com.kiran.nixdeck.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object DeckIcons {
    val Computer = icon("Computer") {
        moveTo(3f, 4f); lineTo(21f, 4f); lineTo(21f, 17f); lineTo(3f, 17f); close()
        moveTo(12f, 17f); lineTo(12f, 21f); moveTo(8f, 21f); lineTo(16f, 21f)
    }
    val Television = icon("Television") {
        moveTo(2f, 4f); lineTo(22f, 4f); lineTo(22f, 18f); lineTo(2f, 18f); close()
        moveTo(8f, 21f); lineTo(16f, 21f)
    }
    val Back = icon("Back", true) {
        moveTo(20f, 12f); lineTo(4f, 12f); moveTo(11f, 5f); lineTo(4f, 12f); lineTo(11f, 19f)
    }
    val Arrow = icon("Open device", true) {
        moveTo(4f, 12f); lineTo(20f, 12f); moveTo(13f, 5f); lineTo(20f, 12f); lineTo(13f, 19f)
    }
    val Refresh = icon("Refresh") {
        moveTo(20f, 9f); curveTo(18f, 3f, 10f, 2f, 6f, 6f)
        curveTo(0f, 12f, 4f, 21f, 12f, 21f); curveTo(16f, 21f, 19f, 19f, 20f, 16f)
        moveTo(20f, 3f); lineTo(20f, 9f); lineTo(14f, 9f)
    }
    val Play = icon("Run command") {
        moveTo(7f, 4f); lineTo(20f, 12f); lineTo(7f, 20f); close()
    }
    val Power = icon("Power") {
        moveTo(12f, 2f); lineTo(12f, 12f)
        moveTo(6f, 5f); curveTo(1f, 9f, 2f, 18f, 8f, 21f)
        curveTo(18f, 25f, 27f, 12f, 18f, 5f)
    }
    val Sleep = icon("Sleep") {
        moveTo(20f, 15f)
        curveTo(13f, 18f, 6f, 11f, 9f, 4f)
        curveTo(2f, 6f, 1f, 15f, 7f, 20f)
        curveTo(12f, 24f, 19f, 21f, 20f, 15f)
        close()
    }
    val Bolt = icon("Wake device") {
        moveTo(14f, 2f); lineTo(4f, 14f); lineTo(11f, 14f)
        lineTo(10f, 22f); lineTo(20f, 10f); lineTo(13f, 10f); close()
    }
    val Remove = icon("Remove device") {
        moveTo(4f, 6f); lineTo(20f, 6f); moveTo(9f, 6f); lineTo(9f, 3f)
        lineTo(15f, 3f); lineTo(15f, 6f); moveTo(6f, 6f); lineTo(7f, 21f)
        lineTo(17f, 21f); lineTo(18f, 6f); moveTo(10f, 10f); lineTo(10f, 17f)
        moveTo(14f, 10f); lineTo(14f, 17f)
    }

    private fun icon(name: String, mirrored: Boolean = false, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = mirrored).apply {
            path(
                fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Square, strokeLineJoin = StrokeJoin.Miter,
                pathFillType = PathFillType.NonZero, pathBuilder = block,
            )
        }.build()
}
