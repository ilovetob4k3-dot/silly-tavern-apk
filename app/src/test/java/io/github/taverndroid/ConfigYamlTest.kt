package io.github.taverndroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ConfigYamlTest {
    private val sample = """
        # top comment
        port: 8000
        backups:
          # Common settings
          common:
            numberOfBackups: 50 # per chat
          chat:
            enabled: true
            maxTotalBackups: -1

        requestProxy:
          enabled: false
          url: "socks5://user:p#ss@example.com:1080"
          bypass:
            - localhost
            - 127.0.0.1
        list:
          - name: a
            enabled: false
        text: |
          enabled: nope
          chat:
        empty: []
        flow: {a: 1}
        single: 'it''s' # why
        allowKeysExposure: false
    """.trimIndent() + "\n"

    private fun changed(edit: ConfigYaml.() -> Unit) = ConfigYaml(sample).apply(edit).toString()

    @Test
    fun readsValues() {
        val yaml = ConfigYaml(sample)
        assertEquals("8000", yaml.get("port"))
        assertEquals(50, yaml.getInt("backups.common.numberOfBackups", 0))
        assertEquals(-1, yaml.getInt("backups.chat.maxTotalBackups", 0))
        assertEquals(true, yaml.getBoolean("backups.chat.enabled", false))
        assertEquals("socks5://user:p#ss@example.com:1080", yaml.get("requestProxy.url"))
        assertEquals(listOf("localhost", "127.0.0.1"), yaml.getList("requestProxy.bypass"))
        assertEquals("it's", yaml.get("single"))
        assertNull(yaml.get("backups.chat"))
        assertNull(yaml.get("enabled")) // only inside a list item and a text
        assertEquals(7, yaml.getInt("nothing.here", 7))
        assertEquals(sample, yaml.toString())
    }

    @Test
    fun changesOneValueOnly() {
        assertEquals(sample.replace("numberOfBackups: 50 # per chat", "numberOfBackups: 20 # per chat"), changed { set("backups.common.numberOfBackups", 20) })
        assertEquals(sample.replace("    enabled: true\n", "    enabled: false\n"), changed { set("backups.chat.enabled", false) })
        assertEquals(sample.replace("  enabled: false\n  url", "  enabled: true\n  url"), changed { set("requestProxy.enabled", true) })
        assertEquals(sample.replace("'it''s' # why", "\"a \\\"b\\\" \\\\ c\" # why"), changed { set("single", "a \"b\" \\ c") })
        assertEquals("a \"b\" \\ c", ConfigYaml(changed { set("single", "a \"b\" \\ c") }).get("single"))
    }

    @Test
    fun changesLists() {
        assertEquals(
            sample.replace("    - localhost\n    - 127.0.0.1\n", "    - \"localhost\"\n    - \"10.0.0.0/8\"\n    - \"*.lan\"\n"),
            changed { setList("requestProxy.bypass", listOf("localhost", "10.0.0.0/8", "*.lan")) },
        )
        assertEquals(sample.replace("  bypass:\n    - localhost\n    - 127.0.0.1\n", "  bypass: []\n"), changed { setList("requestProxy.bypass", emptyList()) })
        assertEquals(sample.replace("empty: []\n", "empty:\n  - \"x\"\n"), changed { setList("empty", listOf("x")) })
    }

    @Test
    fun addsWhatIsMissing() {
        assertEquals(sample.replace("backups:\n", "backups:\n  allowFullDataBackup: true\n"), changed { set("backups.allowFullDataBackup", true) })
        assertEquals(sample + "claude:\n  cachingAtDepth: 0\n", changed { set("claude.cachingAtDepth", 0) })
        assertEquals("claude:\n  extendedTTL: true\n", ConfigYaml("").apply { set("claude.extendedTTL", true) }.toString())
    }

    @Test
    fun refusesWhatItDoesNotUnderstand() {
        for (path in listOf("flow", "flow.b", "text", "backups", "list.x", "port.x")) {
            assertThrows(path, IllegalStateException::class.java) { changed { set(path, 1) } }
        }
        assertThrows(IllegalStateException::class.java) { changed { setList("backups", listOf("x")) } }
        assertThrows(IllegalArgumentException::class.java) { changed { set("single", "two\nlines") } }
    }

    @Test
    fun keepsWindowsLineEnds() {
        val windows = sample.replace("\n", "\r\n")
        assertEquals(windows.replace("port: 8000", "port: 1"), ConfigYaml(windows).apply { set("port", 1) }.toString())
    }
}
