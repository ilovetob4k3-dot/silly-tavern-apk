package io.github.taverndroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackHistoryTest {
    private val st = "http://127.0.0.1:8800/"
    private val lib = "http://127.0.0.1:8800/scripts/extensions/third-party/SillyTavern-CharacterLibrary/app/library.html?csrf=abc"

    @Test
    fun skipsLeftoverHashEntriesOfTheSamePage() {
        // Character Library adds #g1, #g2... for each layer it opens; closing a layer by tapping leaves them behind.
        val urls = listOf(st, lib, "$lib#g1", "$lib#g2")
        assertEquals(-3, BackHistory.stepsToLeavePage(urls, current = 3))
    }

    @Test
    fun goesBackOneEntryWhenThePreviousOneIsAnotherPage() {
        assertEquals(-1, BackHistory.stepsToLeavePage(listOf(st, lib), current = 1))
    }

    @Test
    fun aDifferentQueryIsADifferentPage() {
        val other = lib.replace("csrf=abc", "csrf=xyz")
        assertEquals(-2, BackHistory.stepsToLeavePage(listOf(other, lib, "$lib#g1"), current = 2))
    }

    @Test
    fun nullWhenNoEarlierEntryIsAnotherPage() {
        assertNull(BackHistory.stepsToLeavePage(listOf(lib, "$lib#g1"), current = 1))
        assertNull(BackHistory.stepsToLeavePage(listOf(st), current = 0))
    }

    @Test
    fun countsFromTheCurrentEntryNotTheEndOfTheList() {
        // After going back, entries ahead of the current one are still in the list.
        val urls = listOf(st, lib, "$lib#g1", "$lib#g2")
        assertEquals(-2, BackHistory.stepsToLeavePage(urls, current = 2))
    }
}
