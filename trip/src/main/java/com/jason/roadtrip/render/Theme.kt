package com.jason.roadtrip.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF

/** How the cards are drawn. */
enum class Shape { ROUND, LCARS, SQUARE, CUT }

/** The colours and lettering of a theme. Every one is dark; only the standard look has a light side. */
class Palette(
    val bg: Long, val panel: Long, val line: Long, val text: Long, val dim: Long,
    /** The route in good weather. It has to stay apart from [amber] and [red], which mean caution and danger. */
    val route: Long, val amber: Long, val red: Long, val green: Long, val edge: Long,
    /** The turn card runs from [card] to [cardEnd]; [then] is the strip under it. */
    val card: Long, val cardEnd: Long, val then: Long, val onCard: Long, val onCardDim: Long, val onThen: Long,
    /** What the map's dark and bright parts become. */
    val mapLo: Long, val mapHi: Long,
    val shape: Shape,
    /** Trim: borders and bars, one after the other. */
    val trim: List<Long>,
    val strong: String, val plain: String,
    /** Narrows wide lettering, so everything still fits. */
    val squeeze: Float = 1f,
)

/** Looks for the truck screen. */
enum class Theme(val label: String, val detail: String, val colours: Palette?) {
    STANDARD("Standard", "Like Google Maps, light or dark", null),
    LCARS("LCARS", "Starship computer panels", Palette(
        bg = 0xFF000000, panel = 0xF5000000, line = 0xFF4A3A5C, text = 0xFFFFDDB3, dim = 0xFFCC99CC,
        route = 0xFF88AAFF, amber = 0xFFFFCC33, red = 0xFFFF5544, green = 0xFFFF9900, edge = 0xFF000000,
        card = 0xFFFF9900, cardEnd = 0xFFFF9900, then = 0xFFCC99CC, onCard = 0xFF000000, onCardDim = 0xFF3B2300, onThen = 0xFF000000,
        mapLo = 0xFF08060E, mapHi = 0xFFB08AC4, shape = Shape.LCARS, trim = listOf(0xFFCC99CC, 0xFF9999FF, 0xFFCC6677, 0xFFFFBB77),
        strong = "sans-serif-condensed-medium", plain = "sans-serif-condensed",
    )),
    VICE("Vice", "Neon sunset over the beach", Palette(
        bg = 0xFF170B2B, panel = 0xF0221040, line = 0xFF54307A, text = 0xFFFFF0FA, dim = 0xFFD7A9E3,
        route = 0xFF2DE2E6, amber = 0xFFFFD23F, red = 0xFFFF4D4D, green = 0xFFFF8AD0, edge = 0xFF0B0418,
        card = 0xFFC21E7F, cardEnd = 0xFFC4481A, then = 0xFF6A2AA0, onCard = 0xFFFFFFFF, onCardDim = 0xFFFFE3F0, onThen = 0xFFFFFFFF,
        mapLo = 0xFF1B0D33, mapHi = 0xFFE58AD6, shape = Shape.ROUND, trim = listOf(0xFFFF5FB4, 0xFFFF9A5A, 0xFF2DE2E6),
        strong = "sans-serif-black", plain = "sans-serif-medium", squeeze = .94f,
    )),
    COCKPIT("Glass cockpit", "Airliner navigation display", Palette(
        bg = 0xFF000000, panel = 0xF50A0D10, line = 0xFF3C464E, text = 0xFFFFFFFF, dim = 0xFF5CE1E6,
        route = 0xFFFF4DFF, amber = 0xFFFFBF00, red = 0xFFFF3B30, green = 0xFF3CFF5A, edge = 0xFF000000,
        card = 0xFF101418, cardEnd = 0xFF101418, then = 0xFF1C2329, onCard = 0xFF3CFF5A, onCardDim = 0xFF5CE1E6, onThen = 0xFFFFFFFF,
        mapLo = 0xFF04070A, mapHi = 0xFF8FA3AE, shape = Shape.SQUARE, trim = listOf(0xFF8C98A0),
        strong = "monospace", plain = "monospace", squeeze = .84f,
    )),
    NEON("Cyber", "Night city yellow and cyan", Palette(
        bg = 0xFF07090D, panel = 0xF20D1117, line = 0xFF37404A, text = 0xFFF4F7FA, dim = 0xFF8FB3BF,
        route = 0xFF00E5FF, amber = 0xFFFF9F1C, red = 0xFFFF2A55, green = 0xFFFCEE0A, edge = 0xFF000000,
        card = 0xFFFCEE0A, cardEnd = 0xFFFCEE0A, then = 0xFF00B8CC, onCard = 0xFF0A0A0A, onCardDim = 0xFF3A3700, onThen = 0xFF001417,
        mapLo = 0xFF0A0D13, mapHi = 0xFF5FA8B8, shape = Shape.CUT, trim = listOf(0xFFFCEE0A, 0xFF00E5FF),
        strong = "sans-serif-condensed-medium", plain = "sans-serif-condensed",
    )),
    AURORA("Aurora", "Northern lights over the prairie", Palette(
        bg = 0xFF06131F, panel = 0xF00A2030, line = 0xFF235066, text = 0xFFEFFCF8, dim = 0xFF9CCFCB,
        route = 0xFF5CF2C4, amber = 0xFFFFC857, red = 0xFFFF5C7A, green = 0xFF9DF07A, edge = 0xFF03121A,
        card = 0xFF0A7466, cardEnd = 0xFF5A3FA0, then = 0xFF0B4A55, onCard = 0xFFFFFFFF, onCardDim = 0xFFD5F7EC, onThen = 0xFFFFFFFF,
        mapLo = 0xFF081A28, mapHi = 0xFF86C9C4, shape = Shape.ROUND, trim = listOf(0xFF2F8F83, 0xFF7A5FD0),
        strong = "sans-serif-medium", plain = "sans-serif",
    ));

    /** A small sample of the theme's colours, for lists. */
    fun swatch(size: Int = 96): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val u = size / 12f
        fun bar(top: Float, bottom: Float, color: Long) {
            p.color = color.toInt()
            c.drawRoundRect(RectF(u, top * u, size - u, bottom * u), u, u, p)
        }
        bar(1f, 11f, colours?.mapHi ?: 0xFF33475A)
        bar(1f, 5f, colours?.card ?: 0xFF0E7A4E)
        bar(5.6f, 7.8f, colours?.route ?: 0xFF4FB3FF)
        bar(8.4f, 11f, colours?.trim?.last() ?: 0xFFF3F1EC)
        return b
    }
}
