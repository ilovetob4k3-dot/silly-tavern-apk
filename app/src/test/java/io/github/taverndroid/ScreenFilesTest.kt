package io.github.taverndroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenFilesTest {
    @Test
    fun onlyItsOwnFiles() {
        assertEquals("ui/main.js" to "text/javascript", ScreenFiles.find("/jiuguan-ui/main.js"))
        assertEquals("ui/editor.bundle.js" to "text/javascript", ScreenFiles.find("/jiuguan-ui/editor.bundle.js"))
        assertEquals("ui/ui.css" to "text/css", ScreenFiles.find("/jiuguan-ui/ui.css"))
        for (other in listOf(null, "/", "/script.js", "/jiuguan-ui/", "/jiuguan-ui/../taverndroid.js", "/jiuguan-ui/a/b.js", "/jiuguan-ui/%2e%2e/x.js", "/jiuguan-ui/x.zip", "/x/jiuguan-ui/main.js")) {
            assertNull("$other", ScreenFiles.find(other))
        }
    }
}
