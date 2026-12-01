package de.opennoodle.gallery.buildlogic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ReleaseContentsTest {
  @get:Rule val folder = TemporaryFolder()

  private fun apk(vararg entries: Pair<String, ByteArray>): File = folder.newFile().also { file ->
    ZipOutputStream(file.outputStream()).use { zip ->
      for ((name, bytes) in entries) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
      }
    }
  }

  @Test
  fun `an app without the harness passes`() = assertEquals(
    emptyList<String>(),
    ReleaseContents.check(apk("classes.dex" to "Lde/opennoodle/gallery/app/MainActivity;".toByteArray())),
  )

  @Test
  fun `the harness is found by the text it logs, which renaming classes does not change`() {
    val found = ReleaseContents.check(apk("classes.dex" to byteArrayOf(), "classes2.dex" to "xx\u000dgallery-bench\u0000".toByteArray()))
    assertEquals(1, found.size)
    assertTrue(found.single(), "classes2.dex" in found.single())
  }

  @Test
  fun `the jank hook is found too, as a class and in the manifest, which is UTF-16 or UTF-8`() {
    assertEquals(1, ReleaseContents.check(apk("classes.dex" to "gallery-jank".toByteArray())).size)
    val name = "de.opennoodle.gallery.bench.probe.JankHook"
    for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE)) {
      assertEquals(1, ReleaseContents.check(apk("AndroidManifest.xml" to name.toByteArray(charset))).size)
    }
  }

  @Test
  fun `JankStats itself is not in a release`() =
    assertEquals(1, ReleaseContents.check(apk("META-INF/androidx.metrics_metrics-performance.version" to byteArrayOf())).size)

  @Test
  fun `a dependency on the harness is found before anything is built`() {
    assertEquals(emptyList<String>(), ReleaseContents.checkDependencies(listOf(":core:api", ":ui:design")))
    assertEquals(1, ReleaseContents.checkDependencies(listOf(":core:api", ":bench:probe")).size)
  }

  /** The markers above are only worth anything while the harness contains them. */
  @Test
  fun `the harness still contains what is looked for`() {
    val sources = File("../bench/probe/src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.map { it.readText() }.toList()
    for (marker in ReleaseContents.logTags) assertTrue(marker, sources.any { "\"$marker\"" in it })
    assertTrue(sources.any { "package ${ReleaseContents.PACKAGE}" in it })
  }
}
