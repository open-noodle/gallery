package de.opennoodle.gallery.feature.settings

import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** `feature_message_gallery_test.dart`, `feature_message.service.dart`. */
class WhatsNewTest {
  private val repository = File("../../..")
  private val gallery = Capabilities(setOf(Capability.SharedSpaces), loaded = true)

  @Test
  fun `the batch is the Flutter app's, and so is its release`() {
    val dart = File(repository, "mobile/lib/domain/models/feature_message_gallery.model.dart").readText()
    val (major, minor, patch) = Regex("""galleryFeatureMessageRelease = SemVer\(major: (\d+), minor: (\d+), patch: (\d+)\)""").find(dart)!!.destructured
    assertEquals("$major.$minor.$patch", WhatsNew.RELEASE)
    val batch = dart.substringAfter("galleryFeatureMessageHighlights = [").substringBefore("\n];")
    val names = Regex("""FeatureHighlight\.(\w+),""").findAll(batch.lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")).map { it.groupValues[1] }.toList()
    assertTrue(names.isNotEmpty())
    assertEquals(names, WhatsNew.highlights.map { it.name.replaceFirstChar(Char::lowercase) })
  }

  @Test
  fun `its pictures are in the app`() {
    val models = File(repository, "mobile/lib/domain/models/feature_message.model.dart").readText()
    for (one in WhatsNew.highlights) {
      val image = Regex("""${one.name.replaceFirstChar(Char::lowercase)}\(image: 'assets/feature_message/([^']+)'""").find(models)?.groupValues?.get(1)
      assertEquals(image, one.image)
      assertTrue("$image", File("build/feature-message/feature_message/$image").isFile)
    }
  }

  @Test
  fun `its words are in the nine languages that are kept up`() {
    for (language in listOf("en", "de", "fr", "it", "nl", "pl", "es", "ru", "zh_Hans", "zh_Hant")) {
      val text = File(repository, "i18n/gallery/$language.json").readText()
      for (one in WhatsNew.highlights) for (part in listOf("title", "body")) {
        val key = one.name.replace(Regex("(?<!^)[A-Z]")) { "_${it.value}" }.lowercase() + "_$part"
        assertTrue("$language $key", "\"$key\"" in text)
      }
    }
  }

  @Test
  fun `once, of a later release than was seen`() {
    assertTrue(WhatsNew.isDue("", gallery))
    assertTrue(WhatsNew.isDue("3.0.0", gallery))
    assertTrue(WhatsNew.isDue("6.0.1", gallery))
    assertFalse(WhatsNew.isDue(WhatsNew.RELEASE, gallery))
    assertFalse("an older app after a newer one", WhatsNew.isDue("99.0.0", gallery))
    for ((one, other, newer) in listOf(Triple("5.10.0", "5.9.0", true), Triple("5.6", "5.6.0", false), Triple("5.6.0.1", "5.6.0", true), Triple("5.6.0", "nonsense", true))) {
      assertEquals("$one $other", newer, WhatsNew.isNewer(one, other))
    }
    assertTrue("above Immich's own, which a rebase may bring", WhatsNew.isNewer(WhatsNew.RELEASE, "3.0.0"))
  }

  @Test
  fun `person auto-add is announced only when the server supports it`() {
    val supported = Capabilities(setOf(Capability.SharedSpaces, Capability.SpacePersonAutoAdd), loaded = true)
    val cards = WhatsNew.of(supported, WhatsNew.highlights)
    assertEquals(1, cards.count { it == Highlight.PersonAutoAdd })
    assertEquals(cards - Highlight.PersonAutoAdd, WhatsNew.of(gallery, WhatsNew.highlights))
  }

  @Test
  fun `not before it is known what the server can do, nor about what it cannot`() {
    assertFalse(WhatsNew.isDue("", Capabilities(setOf(Capability.SharedSpaces), loaded = false)))
    val stock = Capabilities(emptySet(), loaded = true)
    assertEquals(emptyList<Highlight>(), WhatsNew.of(stock, listOf(Highlight.SpacesInNav)))
    assertEquals(listOf(Highlight.PersonSearch), WhatsNew.of(stock, listOf(Highlight.SpacesInNav, Highlight.PersonSearch)))
  }
}
