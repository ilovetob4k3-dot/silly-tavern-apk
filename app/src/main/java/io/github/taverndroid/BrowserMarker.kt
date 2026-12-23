package io.github.taverndroid

import java.security.SecureRandom

/**
 * The label a new hidden view carries in its address and title, so cl-helper can find it over
 * DevTools (it looks for the label inside each page's address). A random 128-bit part keeps the
 * label from turning up anywhere else: inside another view's label (jiuguan-1 in jiuguan-10) or in
 * a page whose address a site, a search or a character name could make contain it.
 */
object BrowserMarker {
    private val random = SecureRandom()

    fun of(id: String): String {
        val nonce = ByteArray(16).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        return "jiuguan-$id-$nonce"
    }
}
