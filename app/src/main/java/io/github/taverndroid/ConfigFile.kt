package io.github.taverndroid

import java.io.File
import java.io.IOException

/** Writes config.yaml so that the old one stays as config.yaml.bak and a half-written one never exists. */
object ConfigFile {
    fun write(file: File, text: String) {
        val fresh = File(file.parentFile, "${file.name}.new")
        fresh.writeText(text)
        if (file.exists()) file.copyTo(File(file.parentFile, "${file.name}.bak"), overwrite = true)
        if (!fresh.renameTo(file)) throw IOException(tr("the file could not be replaced", "文件没能替换"))
    }
}
