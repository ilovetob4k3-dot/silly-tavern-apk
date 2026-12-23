package io.github.taverndroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Other apps on the phone can reach 127.0.0.1, so SillyTavern's port always asks for the app's
 * login (the preload checks it; in LAN mode SillyTavern checks it too). The app's own WebView
 * answers only challenges from SillyTavern itself, never from another site.
 */
class LocalLoginTest {
    @Test
    fun localModeStartsNodeWithTheLoginForTheGuard() {
        val env = LocalLogin.serverEnv(lan = false, port = 8800, user = "tavern", password = "pw:1")
        assertEquals("tavern:pw:1", env["JIUGUAN_BASIC_AUTH"])
        assertEquals("8800", env["JIUGUAN_AUTH_PORT"])
    }

    @Test
    fun lanModeKeepsSillyTavernsOwnBasicAuthAndTheGuard() {
        val env = LocalLogin.serverEnv(lan = true, port = 8800, user = "tavern", password = "pw")
        assertEquals("tavern", env["SILLYTAVERN_BASICAUTHUSER_USERNAME"])
        assertEquals("pw", env["SILLYTAVERN_BASICAUTHUSER_PASSWORD"])
        assertEquals("tavern:pw", env["JIUGUAN_BASIC_AUTH"])
    }

    @Test
    fun theWebViewAnswersOnlySillyTavernsOwnChallenge() {
        // Local mode and LAN mode alike (before, local mode cancelled and LAN mode answered any host).
        assertTrue(LocalLogin.answersChallenge("127.0.0.1"))
        assertTrue(LocalLogin.answersChallenge("localhost"))
        assertTrue(LocalLogin.answersChallenge("127.0.0.1:8800"))
        // An iframe or popup from another site asking for basic auth must not get the login.
        assertFalse(LocalLogin.answersChallenge("evil.example"))
        assertFalse(LocalLogin.answersChallenge("127.0.0.1.evil.example"))
        assertFalse(LocalLogin.answersChallenge(null))
    }

    @Test
    fun theAppsOwnRequestsCarryTheLogin() {
        assertEquals("Basic dGF2ZXJuOnB3OjE=", LocalLogin.header("tavern", "pw:1"))
    }
}
