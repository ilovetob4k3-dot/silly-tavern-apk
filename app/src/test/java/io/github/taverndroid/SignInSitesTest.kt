package io.github.taverndroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The page (Character Library) asks the app to open a site's sign-in window by name. Only these
 * names open anything, each at its own fixed https address; nothing the page sends becomes a URL.
 */
class SignInSitesTest {
    @Test
    fun theThreeSitesOpenTheirOwnPages() {
        assertEquals("https://janitorai.com/", SignInSites.find("janitorai")?.url)
        assertEquals("https://character-tavern.com/login", SignInSites.find("chartavern")?.url)
        assertEquals("https://chub.ai/", SignInSites.find("chub")?.url)
    }

    @Test
    fun anythingElseOpensNothing() {
        for (name in listOf(null, "", "JanitorAI", "https://evil.example/", "chub ", "../chub", "javascript:alert(1)")) {
            assertNull("$name", SignInSites.find(name))
        }
    }

    @Test
    fun everySiteIsHttpsWithATitle() {
        for (site in SignInSites.all) {
            assertTrue(site.url, site.url.startsWith("https://"))
            assertTrue(site.key, site.title.isNotBlank())
        }
    }

    @Test
    fun withoutANameTheWindowIsJanitorAis() {
        // App settings' button opens the window with no name, as it always has
        assertEquals("janitorai", SignInSites.forIntent(null).key)
        assertEquals("chub", SignInSites.forIntent("chub").key)
        assertEquals("janitorai", SignInSites.forIntent("nope").key)
    }
}
