package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.model.DeepLink
import de.opennoodle.gallery.core.model.DeepLinkParser
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WidgetViewTest {
  private val active = SessionState.Active(Session(anna, 1))
  private val photo = ShownPhoto(anna.local, id(7), 1)

  @Test
  fun `a photo is shown to whoever it was chosen for, and nobody else`() {
    assertEquals(WidgetView.Photo(photo), widgetView(active, StoredWidget(shown = photo)))
    assertEquals(WidgetView.Without(NoPhoto.Loading), widgetView(SessionState.Active(Session(ben, 2)), StoredWidget(shown = photo)))
    for (without in NoPhoto.entries) for (shown in listOf(photo, null)) {
      for (state in listOf(SessionState.SignedOut, SessionState.Expired(anna))) assertEquals(WidgetView.SignIn, widgetView(state, StoredWidget(shown = shown, without = without)))
    }
    for (without in NoPhoto.entries) assertEquals(WidgetView.Without(without), widgetView(active, StoredWidget(without = without)))
  }

  @Test
  fun `a tap opens the photo, or the memory it is from, or the app as it was`() {
    assertEquals(Route.Asset(id(7)), WidgetView.Photo(photo).route())
    assertEquals(Route.Memory(id(9)), WidgetView.Photo(photo.copy(memory = id(9))).route())
    for (view in NoPhoto.entries.map { WidgetView.Without(it) } + WidgetView.SignIn) assertNull(view.route())
  }

  @Test
  fun `its link is the one the app reads`() {
    for (route in listOf(Route.Asset(id(7)), Route.Memory(id(9)), Route.Memory())) {
      assertEquals(DeepLink.Open(route), DeepLinkParser.parse(linkTo(route)!!, signedIn = true))
    }
    assertNull(linkTo(Route.Settings))
  }
}
