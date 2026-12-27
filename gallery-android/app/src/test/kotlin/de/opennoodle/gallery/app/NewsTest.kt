package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.SearchAt
import de.opennoodle.gallery.app.platform.AndroidWifi
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.settings.WhatsNew
import org.junit.Assert.assertEquals
import org.junit.Test

/** `feature_message.service.dart`, `main_timeline.page.dart`, `login_form.dart`. */
class NewsTest {
  private val session = Session(AccountKey(RemoteId(0, 1), "a"), 3)
  private val server = Capabilities(setOf(Capability.AiStars), loaded = true)

  private fun step(
    restored: Session? = session, navigation: Navigation = Navigation(), settings: AppSettings = AppSettings(), server: Capabilities = this.server,
  ) = newsStep(session, restored, navigation, settings, server)

  @Test
  fun `after an update, on the photos, with nothing in front of them`() {
    assertEquals(NewsStep.Show, step())
    assertEquals(NewsStep.Nothing, step(settings = AppSettings(seenRelease = WhatsNew.RELEASE)))
    assertEquals(NewsStep.Nothing, step(navigation = Navigation(Tab.Library)))
    assertEquals(NewsStep.Nothing, step(navigation = Navigation(search = SearchAt(Tab.Photos, 0, Page.rootOf(Tab.Photos), "{}"))))
    assertEquals("a link that was opened", NewsStep.Nothing, step(navigation = Navigation(pages = listOf(Page(0, Route.People)))))
    assertEquals(NewsStep.Nothing, step(settings = AppSettings(readOnly = true)))
    assertEquals("not known yet", NewsStep.Nothing, step(server = Capabilities.Unknown))
    assertEquals("a server without the news", NewsStep.Nothing, step(server = Capabilities(setOf(Capability.SharedSpaces), loaded = true)))
    assertEquals("stock Immich", NewsStep.Nothing, step(server = Capabilities(loaded = true)))
  }

  @Test
  fun `whoever just signed in, also again, has seen it`() {
    for (restored in listOf(null, session.copy(generation = 2))) {
      assertEquals(NewsStep.MarkSeen, step(restored = restored))
      assertEquals(NewsStep.MarkSeen, step(restored = restored, settings = AppSettings(readOnly = true), server = Capabilities.Unknown))
      assertEquals(NewsStep.Nothing, step(restored = restored, settings = AppSettings(seenRelease = WhatsNew.RELEASE)))
      assertEquals("an older app than was there before", NewsStep.Nothing, step(restored = restored, settings = AppSettings(seenRelease = "99.0.0")))
    }
  }

  @Test
  fun `the name of a Wi-Fi as Android tells it`() {
    for ((raw, name) in listOf("\"Home\"" to "Home", "\"a \"quoted\" one\"" to "a \"quoted\" one", "c3a9" to "c3a9", "<unknown ssid>" to null, "\"\"" to null, "" to null, null to null, "\"" to "\"")) {
      assertEquals(raw, name, AndroidWifi.nameOf(raw))
    }
  }
}
