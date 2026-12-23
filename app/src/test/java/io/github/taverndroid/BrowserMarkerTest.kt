package io.github.taverndroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * cl-helper finds a new view in the DevTools list by `url.includes(marker)`. The marker must not
 * match any other view (jiuguan-1 is inside jiuguan-10) or any page whose address a site or a
 * search can make contain it.
 */
class BrowserMarkerTest {
    @Test
    fun noMarkerIsFoundInsideAnotherViewsMarker() {
        val markers = (1..200).map { BrowserMarker.of(it.toString()) }
        for (a in markers) for (b in markers) {
            if (a !== b) assertFalse("$a is found inside $b", b.contains(a))
        }
    }

    @Test
    fun aPageCannotPredictTheMarker() {
        // A JanitorAI search for "jiuguan-3", or a character named that, must not match view 3.
        val url = "https://janitorai.com/search?q=jiuguan-3#jiuguan-3"
        val marker = BrowserMarker.of("3")
        assertFalse(url.contains(marker))
        assertNotEquals(marker, BrowserMarker.of("3"))
        val nonce = marker.substringAfterLast('-')
        assertTrue("nonce $nonce is under 128 bits", nonce.length >= 32 && nonce.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun theMarkerIsSafeInAUrlFragmentAndATitle() {
        val marker = BrowserMarker.of("12")
        assertTrue(marker, marker.startsWith("jiuguan-12-"))
        assertEquals(marker, marker.filter { it in 'a'..'z' || it in '0'..'9' || it == '-' })
    }
}
