package io.github.taverndroid

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * At start the app unpacks its own SillyTavern over st/app when that is right. It must never put an
 * older SillyTavern over a newer one (an APK from another build path, say): ST has no supported
 * downgrade, and its data was last written by the newer version.
 */
class InstallerBundleTest {
    private val installed120 = "bundle" to "1.20.1-591f1eb+p7459b32bcl1"

    @Test
    fun anOlderBundledSillyTavernNeverReplacesTheInstalledOne() {
        assertFalse(Installer.needsBundle(true, installed120, "1.19.0-1a2b3c4+p0a1bcl1"))
        assertFalse(Installer.needsBundle(true, "bundle" to "1.20.0-474801c", "1.19.1-82b64a4cl1"))
    }

    @Test
    fun keepingTheNewerInstalledOneIsReported() {
        assertTrue(Installer.keepsNewerInstalled(true, installed120, "1.19.0-1a2b3c4cl1"))
        assertFalse(Installer.keepsNewerInstalled(true, installed120, "1.20.1-591f1eb+p99aacl1"))
        assertFalse(Installer.keepsNewerInstalled(true, "upgrade" to "1.20.1", "1.19.0-1a2b3c4cl1"))
    }

    @Test
    fun aNewerOrRebuiltBundleOfTheSameVersionIsUnpacked() {
        assertTrue(Installer.needsBundle(true, installed120, "1.21.0-abcdef0cl1"))
        // Same SillyTavern, different patches or build: unpack, as before.
        assertTrue(Installer.needsBundle(true, installed120, "1.20.1-591f1eb+p99aacl1"))
        assertFalse(Installer.needsBundle(true, installed120, installed120.second))
    }

    @Test
    fun aMissingOrResetInstallIsAlwaysUnpacked() {
        // No server.js, or the marker removed by "修复程序文件" / "回到内置版本": unpack whatever the APK has.
        assertTrue(Installer.needsBundle(false, installed120, "1.19.0-1a2b3c4cl1"))
        assertTrue(Installer.needsBundle(true, null, "1.19.0-1a2b3c4cl1"))
    }

    @Test
    fun anInAppUpgradeIsReplacedOnlyByANewerBundle() {
        val upgraded = "upgrade" to "1.20.1"
        assertFalse(Installer.needsBundle(true, upgraded, "1.19.0-1a2b3c4cl1"))
        assertFalse(Installer.needsBundle(true, upgraded, "1.20.1-591f1ebcl1"))
        assertTrue(Installer.needsBundle(true, upgraded, "1.21.0-abcdef0cl1"))
    }
}
