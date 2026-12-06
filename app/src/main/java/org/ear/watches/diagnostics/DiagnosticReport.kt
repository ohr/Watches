package org.ear.watches.diagnostics

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Packs a diagnostic report: `info.txt` plus the given files, each under its own name. */
object DiagnosticReport {
    fun write(target: File, info: String, files: List<File>) {
        target.parentFile?.mkdirs()
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("info.txt"))
            zip.write(info.toByteArray())
            zip.closeEntry()
            for (file in files.distinctBy { it.name }) {
                if (!file.exists()) continue
                zip.putNextEntry(ZipEntry(file.name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
}
