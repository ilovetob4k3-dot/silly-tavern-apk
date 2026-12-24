package io.github.taverndroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * A phone has no terminal for Character Library's install script, so the app copies cl-helper out of
 * CL's extras/cl-helper/ into SillyTavern's plugins folder: the same files cl-helper's own Update
 * copies (package.json and the top-level .js files), never through a link.
 */
class ClHelperInstallTest {
    @get:Rule val tmp = TemporaryFolder()

    private val st by lazy { tmp.newFolder("st") }
    private val plugins by lazy { File(st, "plugins").apply { mkdirs() } }
    private val extensions by lazy { File(st, "extensions").apply { mkdirs() } }
    private val data by lazy { File(st, "data").apply { mkdirs() } }
    private val install by lazy { ClHelperInstall(plugins, extensions, data) }

    private fun bundle(root: File, version: String, name: String = "cl-helper"): File {
        val dir = File(root, "SillyTavern-CharacterLibrary/extras/cl-helper").apply { mkdirs() }
        File(dir, "package.json").writeText("""{
    "name": "$name",
    "version": "$version",
    "main": "index.js"
}""")
        File(dir, "index.js").writeText("export const v = '$version';\n")
        File(dir, "janitor-lore.js").writeText("// lore $version\n")
        File(dir, "README.md").writeText("not copied")
        File(dir, "test").mkdirs()
        File(dir, "test/x.test.mjs").writeText("not copied")
        return dir
    }

    private fun userExtensions(user: String = "default-user") = File(data, "$user/extensions").apply { mkdirs() }

    @Test
    fun findsCharacterLibraryInstalledForOneUserAndCopiesThePluginFiles() {
        bundle(userExtensions(), "1.15.0")
        val found = install.newestBundle()!!
        assertEquals("1.15.0", found.version)
        assertNull(install.installedVersion())

        val written = install.install(found)

        assertEquals(listOf("index.js", "janitor-lore.js", "package.json"), written.sorted())
        val target = File(plugins, "cl-helper")
        assertEquals("export const v = '1.15.0';\n", File(target, "index.js").readText())
        assertFalse(File(target, "README.md").exists())
        assertFalse(File(target, "test").exists())
        assertEquals("1.15.0", install.installedVersion())
    }

    @Test
    fun globalExtensionsAreSearchedTooAndTheNewestCopyWins() {
        bundle(extensions, "1.14.2")
        bundle(userExtensions(), "1.15.0")
        assertEquals(listOf("1.15.0", "1.14.2"), install.bundles().map { it.version })
    }

    @Test
    fun sillyTavernsOwnDataFoldersAreNotUsers() {
        bundle(userExtensions("_uploads"), "9.9.9")
        bundle(userExtensions(".hidden"), "9.9.9")
        assertNull(install.newestBundle())
    }

    @Test
    fun aFolderThatIsNotClHelperIsIgnored() {
        bundle(userExtensions("a"), "1.0.0", name = "something-else")
        bundle(userExtensions("b"), "1.0.0; rm -rf")
        assertNull(install.newestBundle())
    }

    @Test
    fun updatingKeepsTheOldFilesAsBakAndLeavesOtherFilesAlone() {
        val target = File(plugins, "cl-helper").apply { mkdirs() }
        File(target, "index.js").writeText("old index")
        File(target, "package.json").writeText("""{"name":"cl-helper","version":"1.14.2"}""")
        File(target, "state.json").writeText("kept")
        bundle(userExtensions(), "1.15.0")

        install.install(install.newestBundle()!!)

        assertEquals("1.15.0", install.installedVersion())
        assertEquals("old index", File(target, "index.js.bak").readText())
        assertEquals("kept", File(target, "state.json").readText())
        assertTrue(target.listFiles()!!.none { it.name.contains(".cl-tmp-") })
    }

    @Test
    fun aLinkedPluginFolderIsNeverWrittenThrough() {
        val elsewhere = tmp.newFolder("elsewhere")
        Files.createSymbolicLink(File(plugins, "cl-helper").toPath(), elsewhere.toPath())
        bundle(userExtensions(), "1.15.0")

        expectIOException { install.install(install.newestBundle()!!) }
        assertEquals(0, elsewhere.listFiles()!!.size)
    }

    @Test
    fun aLinkedFileInThePluginFolderIsRefused() {
        val target = File(plugins, "cl-helper").apply { mkdirs() }
        val secret = tmp.newFile("secret.txt").apply { writeText("secret") }
        Files.createSymbolicLink(File(target, "index.js").toPath(), secret.toPath())
        bundle(userExtensions(), "1.15.0")

        expectIOException { install.install(install.newestBundle()!!) }
        assertEquals("secret", secret.readText())
        assertFalse(File(target, "index.js.bak").exists())
        assertTrue(target.listFiles()!!.none { it.name.contains(".cl-tmp-") })
    }

    @Test
    fun aLinkInTheBundleIsNotCopied() {
        val dir = bundle(userExtensions(), "1.15.0")
        val secret = tmp.newFile("secret.js").apply { writeText("secret") }
        Files.createSymbolicLink(File(dir, "evil.js").toPath(), secret.toPath())

        val written = install.install(install.newestBundle()!!)

        assertFalse("evil.js" in written)
        assertFalse(File(plugins, "cl-helper/evil.js").exists())
    }

    @Test
    fun aBundleWithoutIndexJsIsRefused() {
        val dir = bundle(userExtensions(), "1.15.0")
        File(dir, "index.js").delete()

        expectIOException { install.install(install.newestBundle()!!) }
        assertFalse(File(plugins, "cl-helper").exists())
    }

    @Test
    fun aFileWithANulByteIsRefused() {
        val dir = bundle(userExtensions(), "1.15.0")
        File(dir, "janitor-lore.js").writeBytes(byteArrayOf(0x61, 0x00, 0x62))

        expectIOException { install.install(install.newestBundle()!!) }
        assertNull(install.installedVersion())
    }

    private fun expectIOException(block: () -> Unit) {
        try {
            block()
            fail("expected an IOException")
        } catch (_: IOException) {
        }
    }
}
