package io.github.taverndroid

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Colours of the app's own screens, taken from the SillyTavern theme in use: the page sends them over
 * (see assets/ui/themes.js) and they are kept as `#background #text #accent #border`.
 */
class UiColors private constructor(val background: Int, val text: Int, val accent: Int, val border: Int) {
    val light = luminance(background) > 0.4
    /** Less important text. */
    val muted = mix(text, background, 0.82f)
    /** Inside of boxes and buttons. */
    val field = mix(BLACK, background, if (light) 0.06f else 0.3f)
    val pressed = mix(text, background, 0.16f)
    val line = mix(border, background, 0.82f)
    val switchOn = mix(accent, field, 0.44f)

    companion object {
        private const val BLACK = 0xFF000000.toInt()
        // SillyTavern's Dark Lite, its default theme
        private val DEFAULT = UiColors(0xFF171717.toInt(), 0xFFDCDCD2.toInt(), 0xFFE18A24.toInt(), 0xFF000000.toInt())

        /** [saved] in the form described above; anything unreadable, on paper or on screen, gives the default. */
        fun parse(saved: String?): UiColors {
            val parts = saved?.split(" ")?.map { color(it) ?: return DEFAULT } ?: return DEFAULT
            if (parts.size != 4) return DEFAULT
            val (background, text, accent, border) = parts
            if (contrast(background, text) < 3) return DEFAULT
            return UiColors(background, text, if (contrast(background, accent) < 1.5) text else accent, border)
        }

        private fun color(text: String): Int? {
            if (!Regex("#[0-9a-fA-F]{6}").matches(text)) return null
            return text.substring(1).toInt(16) or BLACK
        }

        /** [share] of [over], the rest of [under]. */
        fun mix(over: Int, under: Int, share: Float): Int {
            fun part(shift: Int) = (((over shr shift) and 255) * share + ((under shr shift) and 255) * (1 - share)).roundToInt() shl shift
            return BLACK or part(16) or part(8) or part(0)
        }

        private fun luminance(color: Int): Double {
            fun part(shift: Int): Double {
                val value = ((color shr shift) and 255) / 255.0
                return if (value <= 0.03928) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * part(16) + 0.7152 * part(8) + 0.0722 * part(0)
        }

        /** WCAG contrast, 1 (same) to 21 (black on white). */
        fun contrast(a: Int, b: Int): Double {
            val (dark, bright) = listOf(luminance(a), luminance(b)).sorted()
            return (bright + 0.05) / (dark + 0.05)
        }
    }
}
