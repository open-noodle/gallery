package de.opennoodle.gallery.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import de.opennoodle.gallery.core.model.GeoLink
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.feature.shell.account.AccountLink

/** Previews are not in a store, so an update of the app is found where the server's is. */
val AccountLink.url: String
  get() = when (this) {
    AccountLink.Documentation -> "https://docs.opennoodle.de"
    AccountLink.GitHub -> "https://github.com/open-noodle/gallery"
    AccountLink.Releases -> "https://github.com/open-noodle/gallery/releases/latest"
  }

/** Nothing happens where there is no browser. */
fun Activity.view(url: String) {
  try {
    startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
  } catch (_: ActivityNotFoundException) {
  }
}

/** In whatever app shows maps, or else on the web. */
fun Activity.viewPlace(at: GeoPoint) {
  try {
    startActivity(Intent(Intent.ACTION_VIEW, GeoLink.geo(at).toUri()))
  } catch (_: ActivityNotFoundException) {
    view(GeoLink.openStreetMap(at))
  }
}
