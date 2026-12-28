package io.github.taverndroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiColorsTest {
    private val standard = 0xFF171717.toInt()

    @Test
    fun takesTheThemesColours() {
        val colors = UiColors.parse("#1e1e1e #c6c6c6 #51a0de #2e2e2e")
        assertEquals(0xFF1E1E1E.toInt(), colors.background)
        assertEquals(0xFF51A0DE.toInt(), colors.accent)
        assertFalse(colors.light)
        assertTrue(UiColors.parse("#ffffff #222222 #884400 #cccccc").light)
    }

    @Test
    fun fallsBackWhenItCannotBeRead() {
        for (bad in listOf(null, "", "#fff #000", "red #000000 #000000 #000000", "#1e1e1e #242424 #51a0de #2e2e2e")) {
            assertEquals("$bad", standard, UiColors.parse(bad).background)
        }
        // an accent that can't be told from the background becomes the text colour
        assertEquals(0xFFC6C6C6.toInt(), UiColors.parse("#1e1e1e #c6c6c6 #202020 #2e2e2e").accent)
    }

    @Test
    fun contrastFollowsWcag() {
        assertEquals(21.0, UiColors.contrast(0xFF000000.toInt(), -1), 0.01)
        assertEquals(1.0, UiColors.contrast(-1, -1), 0.01)
    }
}
