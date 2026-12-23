package io.github.taverndroid

/**
 * The login SillyTavern's port asks for, and who answers it.
 *
 * SillyTavern listens on 127.0.0.1, which every app on the phone can reach (and through it, the
 * person's API keys, chats and cl-helper's JanitorAI session). So its port always asks for a login:
 *  - local mode: the app's login (user name and random password from [Prefs], generated once, kept
 *    in the app's private prefs, shown in App settings), checked by runtime/android-preload.cjs,
 *    because SillyTavern's own basic auth works only when it listens on the network;
 *  - LAN mode: SillyTavern's own basic auth, as before (the same login, or each user's own with
 *    perUserBasicAuth), so other devices log in the way SillyTavern expects.
 * The app's WebView answers only SillyTavern's own challenge (loopback host, the realm of the app's
 * server, first attempt), the app's own requests send the header, and Chrome on the phone asks.
 */
object LocalLogin {
    /** Extra environment for the Node process. */
    fun serverEnv(lan: Boolean, port: Int, user: String, password: String): Map<String, String> =
        if (lan) {
            mapOf("SILLYTAVERN_BASICAUTHUSER_USERNAME" to user, "SILLYTAVERN_BASICAUTHUSER_PASSWORD" to password)
        } else {
            mapOf(
                "JIUGUAN_BASIC_AUTH" to "$user:$password",
                "JIUGUAN_AUTH_PORT" to port.toString(),
                "JIUGUAN_AUTH_REALM" to realm(lan, port),
            )
        }

    /**
     * The realm SillyTavern's challenge carries. Local mode: the preload's, naming the app's server
     * (WebView tells the app a challenge's host but not its port). LAN mode: SillyTavern's own.
     */
    fun realm(lan: Boolean, port: Int): String = if (lan) ST_REALM else "SillyTavern (Jiuguan) 127.0.0.1:$port"

    /**
     * Whether the app's WebView answers an HTTP auth challenge with the login: only from a loopback
     * host, only with the realm of the app's own server, and only on the first attempt (a refused
     * login is never sent again: WebView would ask forever).
     */
    fun answersChallenge(host: String?, realm: String?, expectedRealm: String, firstAttempt: Boolean): Boolean {
        if (!firstAttempt || realm != expectedRealm) return false
        val name = host?.trim()?.lowercase()?.substringBefore(':') ?: return false
        return name == "127.0.0.1" || name == "localhost"
    }

    /** SillyTavern's own basic-auth realm (src/middleware/basicAuth.js). */
    private const val ST_REALM = "SillyTavern"

    /** The Authorization header for the app's own requests to SillyTavern. */
    fun header(user: String, password: String): String =
        "Basic " + java.util.Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
}
