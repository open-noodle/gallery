package de.opennoodle.gallery.app

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PhotoInfo
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.feature.people.FaceKey
import de.opennoodle.gallery.feature.places.MapCard
import de.opennoodle.gallery.feature.places.MapServer
import de.opennoodle.gallery.feature.viewer.DetailsContext
import de.opennoodle.gallery.feature.viewer.DateTimeDialog
import de.opennoodle.gallery.feature.viewer.DetailsSource
import de.opennoodle.gallery.feature.viewer.LocalDetailsHaveRested
import de.opennoodle.gallery.feature.viewer.pickerStart
import de.opennoodle.gallery.core.api.takenAt
import kotlinx.coroutines.flow.first
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** The details sheet of the viewer, as the core and the other slices have it. */
@Composable
fun rememberDetails(core: AppCore, model: MainViewModel, activity: Activity): DetailsSource {
  val scope = rememberCoroutineScope()
  return remember(core, model, activity) { AppDetails(core, model, activity, scope) }
}

private class AppDetails(private val core: AppCore, private val model: MainViewModel, private val activity: Activity, scope: CoroutineScope) : DetailsSource {
  override val context: StateFlow<DetailsContext> =
    combine(core.actionContext, core.appSettings.state) { action, settings ->
      DetailsContext(action.viewer, action.preferences, action.isOnline, settings.readOnly, settings.troubleshooting)
    }.stateIn(scope, SharingStarted.Eagerly, DetailsContext(core.viewer(), null, core.connection.link.value?.isAvailable == true, core.appSettings.state.value.readOnly, false))

  override fun info(asset: RemoteId): Flow<PhotoInfo?> = core.collections.photoInfo(asset)

  override suspend fun people(asset: RemoteId, owner: RemoteId?): List<Person> = core.collections.people.on(asset, owner)

  override suspend fun tags(asset: RemoteId): PhotoTags = core.collections.tags.on(asset)

  override suspend fun allTags(): List<Tag>? = core.collections.tags.all()

  override suspend fun face(person: Person): ImageBitmap? = core.faces.load(FaceKey(person.ref, person.updatedAt, FACE_SIDE))

  override suspend fun cover(photo: AssetDetails): ImageBitmap? = photo.ref.remote?.let { core.collectionPictures.photo(it, COVER_SIDE) }

  override fun change(mutation: Mutation): Deferred<MutationResult> = core.mutations.start(mutation)

  override fun canOpen(route: Route) = Registry.canOpen(route)

  /** Pages lie beneath the viewer: it makes way for them. */
  override fun open(route: Route) {
    if (!Registry.canOpen(route)) return
    core.viewer?.close()
    model.navigate { it.push(route) }
  }

  // A tag chip searches the Library for that tag alone. Somebody else holding the phone has no search.
  override val canSearchTags: Boolean get() = !core.appSettings.state.value.readOnly

  override fun searchTag(tag: de.opennoodle.gallery.core.api.Tag) {
    val policy = de.opennoodle.gallery.core.model.Policy(readOnly = core.appSettings.state.value.readOnly)
    val start = de.opennoodle.gallery.core.rest.search.SearchStart.tag("${tag.id}", tag.value)
    var opened = false
    model.navigate { now -> searchLibrary(core, now, policy, start, de.opennoodle.gallery.core.rest.search.SearchSpaces())?.also { opened = true } ?: now }
    if (opened) core.viewer?.close()
  }

  override fun viewPlace(at: GeoPoint) = activity.viewPlace(at)

  @Composable
  override fun MapPicture(at: GeoPoint, onOpen: () -> Unit, modifier: Modifier) {
    val server by core.mapServer.collectAsStateWithLifecycle(MapServer(isOnline = false))
    // A server with maps off has none to show, also of one photo.
    if (server.isOff) return
    MapCard(at, server, core.mapEngine, tr(S.location), onOpen, modifier, height = 150.dp, zoom = MAP_ZOOM, mayDraw = LocalDetailsHaveRested.current)
  }

  @Composable
  override fun EditLocation(asset: RemoteId, onClose: (MutationResult?) -> Unit) {
    val result = remember(asset) { arrayOfNulls<MutationResult>(1) }
    EditLocationOf(listOf(asset), core, onEdited = { result[0] = it }) { onClose(result[0]) }
  }

  private companion object {
    const val FACE_SIDE = 192
    const val COVER_SIDE = 144

    /** As the Flutter app's small map (`exif_map.dart`). */
    const val MAP_ZOOM = 12.0
  }
}

/**
 * The date and time of [assets], for a selection (16) to show: one photo opens on its own date in its zone, several on now here
 * (`edit_datetime.action.dart`).
 */
@Composable
fun EditDateTimeOf(assets: List<RemoteId>, core: AppCore, onDismiss: () -> Unit, onSave: (java.time.OffsetDateTime) -> Unit) {
  val here = remember { java.time.ZoneId.systemDefault() }
  val start by produceState<Pair<java.time.LocalDateTime, String>?>(null, assets) {
    val one = assets.singleOrNull()
    val exif = one?.let { core.collections.photoInfo(it).first()?.exif }
    val taken = if (exif?.takenAt != null) takenAt(exif, 0L, here) else java.time.ZonedDateTime.now(here)
    value = pickerStart(taken, exif?.timeZone, here).let { (at, zone) -> at to zone.id }
  }
  start?.let { (at, zone) -> DateTimeDialog(at, zone, onSave, onDismiss) }
}
