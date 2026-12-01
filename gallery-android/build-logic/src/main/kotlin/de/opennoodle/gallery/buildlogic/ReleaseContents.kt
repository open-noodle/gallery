package de.opennoodle.gallery.buildlogic

import java.io.File
import java.util.zip.ZipFile

/** The benchmark harness drives the app by itself and logs what it sees: it is in no build people are given. */
object ReleaseContents {
  internal const val PACKAGE = "de.opennoodle.gallery.bench"

  /** R8 renames classes, not the text they log under. */
  internal val logTags = listOf("gallery-bench", "gallery-jank")
  private const val JANK_STATS = "androidx.metrics"

  fun check(apk: File): List<String> = ZipFile(apk).use { zip ->
    zip.entries().asSequence().mapNotNull { entry ->
      val found = when {
        entry.name.endsWith(".dex") -> find(zip.getInputStream(entry).readBytes(), logTags + PACKAGE.replace('.', '/') + PACKAGE)
        entry.name == "AndroidManifest.xml" -> find(zip.getInputStream(entry).readBytes(), listOf(PACKAGE))
        JANK_STATS in entry.name -> JANK_STATS
        else -> null
      }
      found?.let { "${entry.name} contains $it" }
    }.toList()
  }

  fun checkDependencies(projects: Collection<String>): List<String> =
    projects.filter { it == ":bench" || it.startsWith(":bench:") }.map { "a release depends on $it" }

  private fun find(bytes: ByteArray, markers: List<String>): String? {
    val narrow = String(bytes, Charsets.ISO_8859_1)
    return markers.firstOrNull { it in narrow || String(it.toByteArray(Charsets.UTF_16LE), Charsets.ISO_8859_1) in narrow }
  }
}
