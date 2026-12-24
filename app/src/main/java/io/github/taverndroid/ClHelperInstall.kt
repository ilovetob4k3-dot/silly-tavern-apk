package io.github.taverndroid

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * Puts Character Library's cl-helper plugin into SillyTavern's plugins folder, from the copy CL ships
 * in its extras/cl-helper/ folder. On a computer CL's install script does this; a phone has no
 * terminal, so the app does the one copy. Once installed, CL's own Update (Settings > Info) keeps it
 * current. The files are the ones cl-helper's Update copies: package.json and the top-level .js files.
 *
 * CL can be installed for everyone ([extensions]) or for one user (data/<user>/extensions); both are
 * searched and the newest copy wins. Nothing is read or written through a symbolic link.
 */
class ClHelperInstall(private val plugins: File, private val extensions: File, private val data: File) {
    data class Bundle(val dir: File, val version: String)

    private val target get() = File(plugins, FOLDER)

    /** Every copy of cl-helper inside an installed extension, newest first. */
    fun bundles(): List<Bundle> {
        val roots = mutableListOf(extensions)
        data.listFiles()?.sortedBy { it.name }?.forEach { user ->
            if (user.isDirectory && !Fs.isLink(user) && !user.name.startsWith("_") && !user.name.startsWith(".")) {
                roots += File(user, "extensions")
            }
        }
        val found = mutableListOf<Bundle>()
        for (root in roots) {
            root.listFiles()?.sortedBy { it.name }?.forEach { ext ->
                val dir = File(ext, "extras/$FOLDER")
                val version = clHelperVersion(File(dir, "package.json"))
                if (version != null) found += Bundle(dir, version)
            }
        }
        return found.sortedWith { a, b -> Fs.compareVersions(b.version, a.version) }
    }

    fun newestBundle(): Bundle? = bundles().firstOrNull()

    /** The version of the cl-helper in SillyTavern's plugins folder, or null if there is none. */
    fun installedVersion(): String? = if (Fs.isLink(target)) null else clHelperVersion(File(target, "package.json"))

    /**
     * Copies [bundle] into plugins/cl-helper/ and returns the names it wrote. Each file goes to a new
     * temporary file first and is then renamed into place, index.js last (until it lands a restart
     * still loads the old one, which never imports a file the new ones add). Replaced files are kept
     * as .bak; other files in the folder are left alone.
     */
    fun install(bundle: Bundle): List<String> {
        val names = fileNames(bundle.dir)
        for (required in listOf("package.json", "index.js")) {
            if (required !in names) throw IOException("Character Library's copy of cl-helper has no $required")
        }
        val contents = names.associateWith { name ->
            val bytes = Files.readAllBytes(File(bundle.dir, name).toPath())
            if (bytes.size > MAX_BYTES) throw IOException("$name is larger than ${MAX_BYTES / 1024 / 1024} MB")
            if (0.toByte() in bytes) throw IOException("$name is not a text file")
            bytes
        }
        if (clHelperVersion(contents.getValue("package.json").decodeToString()) == null) {
            throw IOException("Character Library's cl-helper package.json is not cl-helper's")
        }

        if (Fs.isLink(target)) throw IOException("plugins/$FOLDER is a link; the app does not write through it")
        if (target.exists() && !target.isDirectory) throw IOException("plugins/$FOLDER is a file, not a folder")
        for (name in names) {
            if (Fs.isLink(File(target, name))) throw IOException("plugins/$FOLDER/$name is a link; the app does not write through it")
        }
        if (!target.isDirectory && !target.mkdirs()) throw IOException("could not create plugins/$FOLDER")

        val suffix = ".cl-tmp-${UUID.randomUUID()}"
        val temps = mutableListOf<File>()
        try {
            for (name in names) {
                val temp = File(target, name + suffix)
                Files.write(temp.toPath(), contents.getValue(name), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                temps += temp
            }
            for (name in names.filter { it != "index.js" } + "index.js") {
                val final = File(target, name)
                if (Files.isRegularFile(final.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    Files.copy(final.toPath(), File(target, "$name.bak").toPath(),
                        StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS)
                }
                Files.move(File(target, name + suffix).toPath(), final.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }
        } finally {
            temps.forEach { Files.deleteIfExists(it.toPath()) }
        }
        return names
    }

    companion object {
        const val FOLDER = "cl-helper"
        /** cl-helper's own limits for its Update. */
        private const val MAX_BYTES = 2 * 1024 * 1024
        private val JS_NAME = Regex("""^[A-Za-z0-9][\w.-]*\.js$""")
        private val VERSION = Regex("""^[\w.\-+]{1,32}$""")
        private val NAME_FIELD = Regex(""""name"\s*:\s*"([^"]*)"""")
        private val VERSION_FIELD = Regex(""""version"\s*:\s*"([^"]*)"""")

        /** The plugin's files in [dir], the way cl-helper's Update picks them: regular files only, sorted. */
        fun fileNames(dir: File): List<String> =
            (dir.listFiles() ?: emptyArray())
                .filter { Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
                .map { it.name }
                .filter { it == "package.json" || JS_NAME.matches(it) }
                .sorted()

        private fun clHelperVersion(packageJson: File): String? {
            if (!Files.isRegularFile(packageJson.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
            if (packageJson.length() > MAX_BYTES) return null
            return clHelperVersion(runCatching { packageJson.readText() }.getOrNull() ?: return null)
        }

        private fun clHelperVersion(json: String): String? {
            if (NAME_FIELD.find(json)?.groupValues?.get(1) != FOLDER) return null
            return VERSION_FIELD.find(json)?.groupValues?.get(1)?.takeIf { VERSION.matches(it) }
        }
    }
}
