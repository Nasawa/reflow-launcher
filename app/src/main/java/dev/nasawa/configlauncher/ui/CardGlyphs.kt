package dev.nasawa.configlauncher.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke

/**
 * #362 RW-2: the app has no icon library, so a card's named Material symbols are drawn here, in a 24-unit box.
 * An unknown name draws a plain ring, never nothing, so a button or icon with a typo still has a visible target.
 * (Adding a name is one `when` branch.)
 */
internal object CardGlyphs {
    val NAMES = listOf("refresh", "open_in_new", "arrow_forward", "arrow_back", "check", "close", "add", "remove", "warning", "info", "dashboard", "link")

    fun DrawScope.glyph(name: String, color: Color, sizePx: Float) {
        val u = sizePx / 24f
        val stroke = Stroke(width = 2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun p(x: Float, y: Float) = Offset(x * u, y * u)
        fun line(a: Offset, b: Offset) = drawLine(color, a, b, strokeWidth = 2f * u, cap = StrokeCap.Round)
        when (name) {
            "refresh" -> {
                drawArc(color, startAngle = -50f, sweepAngle = 280f, useCenter = false, topLeft = p(4f, 4f), size = Size(16f * u, 16f * u), style = stroke)
                val head = Path().apply { moveTo(p(14f, 2.5f).x, p(14f, 2.5f).y); lineTo(p(19f, 5f).x, p(19f, 5f).y); lineTo(p(14f, 8.5f).x, p(14f, 8.5f).y) }
                drawPath(head, color, style = stroke)
            }
            "open_in_new" -> {
                val box = Path().apply { moveTo(p(10f, 5f).x, p(10f, 5f).y); lineTo(p(5f, 5f).x, p(5f, 5f).y); lineTo(p(5f, 19f).x, p(5f, 19f).y); lineTo(p(19f, 19f).x, p(19f, 19f).y); lineTo(p(19f, 14f).x, p(19f, 14f).y) }
                drawPath(box, color, style = stroke)
                line(p(12f, 12f), p(20f, 4f)); line(p(14f, 4f), p(20f, 4f)); line(p(20f, 4f), p(20f, 10f))
            }
            "arrow_forward" -> { line(p(4f, 12f), p(20f, 12f)); line(p(14f, 6f), p(20f, 12f)); line(p(14f, 18f), p(20f, 12f)) }
            "arrow_back" -> { line(p(20f, 12f), p(4f, 12f)); line(p(10f, 6f), p(4f, 12f)); line(p(10f, 18f), p(4f, 12f)) }
            "check" -> { line(p(5f, 13f), p(10f, 18f)); line(p(10f, 18f), p(19f, 7f)) }
            "close" -> { line(p(6f, 6f), p(18f, 18f)); line(p(18f, 6f), p(6f, 18f)) }
            "add" -> { line(p(12f, 5f), p(12f, 19f)); line(p(5f, 12f), p(19f, 12f)) }
            "remove" -> line(p(5f, 12f), p(19f, 12f))
            "warning" -> {
                val t = Path().apply { moveTo(p(12f, 4f).x, p(12f, 4f).y); lineTo(p(21f, 20f).x, p(21f, 20f).y); lineTo(p(3f, 20f).x, p(3f, 20f).y); close() }
                drawPath(t, color, style = stroke)
                line(p(12f, 10f), p(12f, 14f)); drawCircle(color, 1.1f * u, p(12f, 17f))
            }
            "info" -> {
                drawCircle(color, 9f * u, p(12f, 12f), style = stroke)
                line(p(12f, 11f), p(12f, 16f)); drawCircle(color, 1.1f * u, p(12f, 7.8f))
            }
            "dashboard" -> {
                drawRect(color, p(4f, 4f), Size(7f * u, 9f * u), style = stroke); drawRect(color, p(13f, 4f), Size(7f * u, 5f * u), style = stroke)
                drawRect(color, p(13f, 11f), Size(7f * u, 9f * u), style = stroke); drawRect(color, p(4f, 15f), Size(7f * u, 5f * u), style = stroke)
            }
            "link" -> {
                line(p(9f, 15f), p(15f, 9f))
                drawArc(color, 90f, 180f, false, p(3f, 8f), Size(8f * u, 8f * u), style = stroke)
                drawArc(color, -90f, 180f, false, p(13f, 8f), Size(8f * u, 8f * u), style = stroke)
            }
            else -> drawCircle(color, 8f * u, p(12f, 12f), style = stroke)
        }
    }
}
