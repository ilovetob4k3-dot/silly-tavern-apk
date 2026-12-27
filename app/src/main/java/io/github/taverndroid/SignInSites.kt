package io.github.taverndroid

/**
 * The sites whose own sign-in page the app can show for Character Library ([SignInBrowserActivity]).
 * The page asks by name ([MainActivity]'s openSiteBrowser); only these names open anything, each at
 * its fixed address. The window shares cookies and storage with the hidden views cl-helper drives,
 * so what the site keeps after signing in is there for cl-helper to read.
 */
object SignInSites {
    data class Site(val key: String, val title: String, val url: String)

    val all = listOf(
        Site("janitorai", "JanitorAI", "https://janitorai.com/"),
        Site("chartavern", "CharacterTavern", "https://character-tavern.com/login"),
        Site("chub", "Chub", "https://chub.ai/"),
    )

    fun find(key: String?): Site? = all.firstOrNull { it.key == key }

    /** The window opened with no name (App settings' JanitorAI button) is JanitorAI's, as it always was. */
    fun forIntent(key: String?): Site = find(key) ?: all.first()
}
