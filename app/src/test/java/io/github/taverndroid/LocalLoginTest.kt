package io.github.taverndroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Other apps on the phone can reach 127.0.0.1, so in local mode SillyTavern's port asks for the
 * app's login (the preload checks it). In LAN mode SillyTavern's own basic auth checks it, as
 * before. The app's WebView sends the login only to SillyTavern: the challenge must come from a
 * loopback host with the realm of the app's server, and a rejected login is never sent again.
 */
class LocalLoginTest {
    private val ours = LocalLogin.realm(lan = false, port = 8800)

    @Test
    fun localModeStartsNodeWithTheLoginAndRealmForTheGuard() {
        val env = LocalLogin.serverEnv(lan = false, port = 8800, user = "tavern", password = "pw:1")
        assertEquals("tavern:pw:1", env["JIUGUAN_BASIC_AUTH"])
        assertEquals("8800", env["JIUGUAN_AUTH_PORT"])
        assertEquals(ours, env["JIUGUAN_AUTH_REALM"])
        assertEquals("SillyTavern (Jiuguan) 127.0.0.1:8800", ours)
        assertFalse(env.containsKey("SILLYTAVERN_BASICAUTHUSER_PASSWORD"))
    }

    @Test
    fun lanModeLeavesTheCheckToSillyTavernsOwnBasicAuth() {
        // With enableUserAccounts + perUserBasicAuth, other devices log in with each user's own
        // credentials; a second check in the preload would refuse them all.
        val env = LocalLogin.serverEnv(lan = true, port = 8800, user = "tavern", password = "pw")
        assertEquals(mapOf("SILLYTAVERN_BASICAUTHUSER_USERNAME" to "tavern", "SILLYTAVERN_BASICAUTHUSER_PASSWORD" to "pw"), env)
        assertEquals("SillyTavern", LocalLogin.realm(lan = true, port = 8800))
    }

    @Test
    fun theWebViewAnswersSillyTavernsOwnChallenge() {
        assertTrue(LocalLogin.answersChallenge("127.0.0.1", ours, ours, firstAttempt = true))
        assertTrue(LocalLogin.answersChallenge("localhost", ours, ours, firstAttempt = true))
        val lan = LocalLogin.realm(lan = true, port = 8800)
        assertTrue(LocalLogin.answersChallenge("127.0.0.1", lan, lan, firstAttempt = true))
    }

    @Test
    fun anotherLocalServerNeverGetsTheLogin() {
        // A TTS or image server on another loopback port with its own basic auth, which the
        // SillyTavern page talks to (audio.src = http://localhost:8020/...).
        for (realm in listOf("XTTS", "Restricted", "SillyTavern", "SillyTavern (Jiuguan) 127.0.0.1:9999", "", null)) {
            assertFalse("realm $realm", LocalLogin.answersChallenge("localhost", realm, ours, firstAttempt = true))
        }
    }

    @Test
    fun aRejectedLoginIsNotSentAgain() {
        // WebView asks again when the server refused the answer; answering again loops forever.
        assertFalse(LocalLogin.answersChallenge("127.0.0.1", ours, ours, firstAttempt = false))
    }

    @Test
    fun otherHostsNeverGetTheLogin() {
        for (host in listOf("evil.example", "127.0.0.1.evil.example", "localhost.evil.example", "", null)) {
            assertFalse("host $host", LocalLogin.answersChallenge(host, ours, ours, firstAttempt = true))
        }
    }

    @Test
    fun theAppsOwnRequestsCarryTheLogin() {
        assertEquals("Basic dGF2ZXJuOnB3OjE=", LocalLogin.header("tavern", "pw:1"))
    }
}
