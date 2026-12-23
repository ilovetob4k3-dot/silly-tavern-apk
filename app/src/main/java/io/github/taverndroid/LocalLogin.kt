package io.github.taverndroid

/**
 * The login SillyTavern's port asks for, and who answers it.
 *
 * SillyTavern listens on 127.0.0.1, which every app on the phone can reach (and through it, the
 * person's API keys, chats and cl-helper's JanitorAI session). So its port always asks for the
 * app's login: user name and random password from [Prefs] (generated once, kept in the app's
 * private prefs, shown in App settings). runtime/android-preload.cjs checks it in Node; in LAN mode
 * SillyTavern's own basic auth checks it as well. The app's WebView answers the challenge itself,
 * the app's own requests send the header, and Chrome on the phone asks the person.
 */
object LocalLogin {
    /** Extra environment for the Node process. */
    fun serverEnv(lan: Boolean, port: Int, user: String, password: String): Map<String, String> {
        val env = linkedMapOf(
            "JIUGUAN_BASIC_AUTH" to "$user:$password",
            "JIUGUAN_AUTH_PORT" to port.toString(),
        )
        if (lan) {
            env["SILLYTAVERN_BASICAUTHUSER_USERNAME"] = user
            env["SILLYTAVERN_BASICAUTHUSER_PASSWORD"] = password
        }
        return env
    }

    /** Whether the app's WebView answers an HTTP auth challenge from [host]: SillyTavern's only. */
    fun answersChallenge(host: String?): Boolean {
        val name = host?.trim()?.lowercase()?.substringBefore(':') ?: return false
        return name == "127.0.0.1" || name == "localhost"
    }

    /** The Authorization header for the app's own requests to SillyTavern. */
    fun header(user: String, password: String): String =
        "Basic " + java.util.Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
}
