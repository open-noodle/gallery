package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SessionState

/** What a widget shows. */
sealed interface WidgetView {
  data class Photo(val photo: ShownPhoto) : WidgetView
  /** [family]: of the collection it is set to (`album`, `space`, `person`), which the message names; null for none. */
  data class Without(val reason: NoPhoto, val family: String? = null) : WidgetView
  data object SignIn : WidgetView
}

/** Pure. A photo of another account is nobody's to see, wherever it comes from. */
fun widgetView(session: SessionState, widget: StoredWidget): WidgetView {
  if (session !is SessionState.Active) return WidgetView.SignIn
  val shown = widget.shown
  return when {
    shown == null -> WidgetView.Without(widget.without, widget.settingsOf(session.session.account).choice.source.family)
    shown.account != session.session.account.local -> WidgetView.Without(NoPhoto.Loading)
    else -> WidgetView.Photo(shown)
  }
}

/** Where a tap leads: to the photo, within the album it is from, and from a memory's to the memory. Null: the app as it was left. */
fun WidgetView.route(): Route? = when (this) {
  is WidgetView.Photo -> photo.memory?.let { Route.Memory(it) } ?: Route.Asset(photo.asset, photo.album, photo.space.takeIf { photo.album == null })
  is WidgetView.Without, WidgetView.SignIn -> null
}

/** As `DeepLinkParser` reads it. The app opens it itself, so no other app that claims the scheme is asked. */
fun linkTo(route: Route): String? = when (route) {
  is Route.Asset -> "noodle-gallery://asset?id=${route.id}" + (route.album?.let { "&in=album:$it" } ?: route.space?.let { "&in=space:$it" }).orEmpty()
  is Route.Memory -> "noodle-gallery://memory" + route.id?.let { "?id=$it" }.orEmpty()
  else -> null
}
