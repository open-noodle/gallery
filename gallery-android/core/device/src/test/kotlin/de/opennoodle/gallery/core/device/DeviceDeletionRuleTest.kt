package de.opennoodle.gallery.core.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Nothing deletes from the media store but one file, and that file nothing but behind [de.opennoodle.gallery.core.api.DeviceDeletionSwitch]
 * or an allowance for photos the server deleted (16d; owner, 2026-12-06), the trash mirror's moves both ways included (33). Every file that ships is read: all modules, the app included.
 */
class DeviceDeletionRuleTest {
  private class Rule(val pattern: Regex, val why: String, val files: Set<String> = emptySet())

  private val root = File(System.getProperty("user.dir")).resolve("../..").canonicalFile.also {
    check(it.resolve("settings.gradle.kts").exists()) { "not the root of gallery-android: $it" }
  }

  /** Every file of `src/main` of every module, by its name, without its comments. */
  private val sources: Map<File, String> by lazy {
    root.walkTopDown().onEnter { it.name != "build" && !it.name.startsWith(".") }
      // Test support never ships (the module graph holds that): its fakes may be deleters.
      .filter { it.isFile && it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath && !it.relativeTo(root).invariantSeparatorsPath.startsWith("testing/") }
      .associateWith { code(it.readText()) }
  }

  private fun code(text: String) = text.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") || it.trimStart().startsWith("/**") }.joinToString("\n")

  private fun violations(name: String, code: String) = RULES.filter { name !in it.files && it.pattern.containsMatchIn(code) }.map { it.why }

  @Test
  fun `nothing deletes from the media store around the one deleter`() {
    assertTrue("${sources.size} files", sources.size > 500)
    val found = sources.mapNotNull { (file, code) -> violations(file.name, code).takeIf { it.isNotEmpty() }?.let { "${file.relativeTo(root)}: $it" } }
    assertEquals(emptyList<String>(), found)
  }

  @Test
  fun `the switch is one constant, and the first thing the deleter asks`() {
    val switch = source("DeviceDeletion.kt")
    assertTrue(switch.contains("object DeviceDeletionSwitch {\n  val isOn: Boolean = true\n}"))
    assertEquals(1, sources.values.sumOf { Regex("""object DeviceDeletionSwitch\b""").findAll(it).count() })
    val deleter = source("MediaStoreDeleter.kt")
    assertTrue(
      deleter.contains(
        "  override suspend fun remove(files: List<DeviceKey>, trash: Boolean): Set<DeviceKey> {\n    if (!DeviceDeletionSwitch.isOn) return emptySet()",
      ),
    )
    // Bringing files back out of the phone's trash (slice 33, mirroring) asks the switch first too.
    assertTrue(
      deleter.contains(
        "  override suspend fun restore(files: List<DeviceKey>): Untrashed {\n    if (!DeviceDeletionSwitch.isOn) return Untrashed()",
      ),
    )
    assertEquals(1, Regex("""override suspend fun restore\(""").findAll(deleter).count())
    // The allowance's own way is the only other one.
    assertEquals(1, Regex("""override suspend fun remove\(allowance: DeletedOnServerAllowance\)""").findAll(deleter).count())
    assertEquals(2, Regex("""override suspend fun remove\(""").findAll(deleter).count())
    // What the app makes of the checked deleter follows the switch.
    val checked = source("CheckedDeletion.kt")
    assertTrue(checked.contains("this(types, originals, server, remover, DeviceDeletionSwitch.isOn,"))
    assertTrue(checked.contains("class CheckedDeletion internal constructor("))
    // So does the trash mirror's.
    val mirror = source("TrashMirrorCopies.kt")
    assertTrue(mirror.contains("this(types, originals, remover, restorer, DeviceDeletionSwitch.isOn,"))
    assertTrue(mirror.contains("class TrashMirrorCopies internal constructor("))
  }

  @Test
  fun `every rule can fail`() {
    for (code in listOf(
      "MediaStore.createDeleteRequest(resolver, uris)", "MediaStore.createTrashRequest(resolver, uris, true)", "context.contentResolver.delete(uri, null)",
      "resolver.delete(uri, null, null)", "values.put(MediaStore.MediaColumns.IS_TRASHED, 1)", "class Mine : PhotoRemover {",
      "val r = PhotoRemover { _, _ -> emptySet() }", "object X : DeletedOnServerRemover {", "DeletedOnServerAllowance(keys)",
      "MediaStoreDeleter(app, questions)", "class Other : DeviceDeletion {", "RecoverableSecurityException",
      "class Mine : PhotoRestorer {", "MediaStore.createTrashRequest(resolver, uris, false)", "class Other : DeviceTrashMirroring {",
    )) assertTrue(code, violations("Elsewhere.kt", code).isNotEmpty())
  }

  private fun source(name: String) = sources.entries.single { it.key.name == name }.value

  private companion object {
    val RULES = listOf(
      Rule(Regex("""createDeleteRequest|createTrashRequest|RecoverableSecurityException"""), "a deletion from the media store", setOf("MediaStoreDeleter.kt")),
      // AndroidDeviceLibrary discards its own download that never finished, a pending row no other app has seen.
      Rule(Regex("""(?i)resolver\.delete\("""), "a deletion through the content resolver", setOf("MediaStoreDeleter.kt", "AndroidDeviceLibrary.kt")),
      Rule(Regex("""IS_TRASHED\s*,"""), "a photo put into the phone's trash"),
      Rule(
        Regex("""\b(PhotoRemover|PhotoRestorer|DeletedOnServerRemover)\b"""), "another deleter",
        setOf("MediaStoreDeleter.kt", "CheckedDeletion.kt", "DeletedOnServerCopies.kt", "TrashMirrorCopies.kt"),
      ),
      Rule(Regex("""\bDeletedOnServerAllowance\("""), "an allowance made outside the checks", setOf("DeletedOnServerCopies.kt")),
      Rule(Regex("""\bMediaStoreDeleter\("""), "the deleter outside of what checks", setOf("AppGraph.kt", "MediaStoreDeleter.kt")),
      Rule(Regex("""(class|object)\s[^{]*:\s*[^{]*\bDeviceDeletion\b\s*\{"""), "another device deletion", setOf("DeviceDeletion.kt", "CheckedDeletion.kt")),
      Rule(Regex("""(class|object)\s[^{]*:\s*[^{]*\bDeviceTrashMirroring\b\s*\{"""), "another trash mirror", setOf("TrashMirror.kt", "TrashMirrorCopies.kt")),
    )
  }
}
