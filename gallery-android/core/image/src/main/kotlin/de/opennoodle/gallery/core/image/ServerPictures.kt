package de.opennoodle.gallery.core.image

import android.content.Context
import de.opennoodle.gallery.core.api.ImageSettings
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.fetchMedia
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.CoroutineScope

/** The pictures of [session]'s server and of this phone. */
fun serverPictures(context: Context, scope: CoroutineScope, settings: ImageSettings, connection: ServerConnection, session: () -> Session?) = Images(
  context, scope, settings,
  { location ->
    val current = session() ?: throw AppException(AppError.Unauthorized)
    connection.fetchMedia(current, location.path, location.query)
  },
  connection.link,
)
