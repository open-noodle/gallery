package de.opennoodle.gallery.feature.places

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.MapSettings
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.GroupingRow
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.map.Ground
import de.opennoodle.gallery.ui.map.MapCluster
import de.opennoodle.gallery.ui.map.MapContent
import de.opennoodle.gallery.ui.map.MapListener
import de.opennoodle.gallery.ui.map.MapMarker
import de.opennoodle.gallery.ui.map.MapPosition
import de.opennoodle.gallery.ui.map.MapState
import de.opennoodle.gallery.ui.map.MarkerPictures
import de.opennoodle.gallery.ui.map.rememberMapState
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

interface MapActions {
  fun shows(bounds: GeoBounds, zoom: Double)
  fun choose(edit: (MapSettings) -> MapSettings)
  suspend fun details(rows: List<RowKey>): List<AssetDetails>
  fun back()
}

/** [isOnTop]: no other page lies over it. Null [onOpen]: there is no viewer yet. */
@Composable
fun MapPage(model: MapModel, at: GeoPoint?, kit: MapKit, pictures: PlacePictures, host: PhotosHost, onOpen: OpenPhoto?, isOnTop: Boolean, onBack: () -> Unit, modifier: Modifier = Modifier) {
  LaunchedEffect(model, isOnTop) { model.cover(!isOnTop) }
  val state by model.state.collectAsStateWithLifecycle()
  val actions = remember(model, onBack) {
    object : MapActions {
      override fun shows(bounds: GeoBounds, zoom: Double) = model.shows(bounds, zoom)
      override fun choose(edit: (MapSettings) -> MapSettings) = model.choose(edit)
      override suspend fun details(rows: List<RowKey>) = model.details(rows)
      override fun back() = onBack()
    }
  }
  MapScreen(state, at, kit, pictures, host, onOpen, actions, modifier, isOnTop)
}

/** Every photo where it was taken, and those in sight as a list: below the map, or beside it where there is room. */
@Composable
fun MapScreen(
  state: MapPageState, at: GeoPoint?, kit: MapKit, pictures: PlacePictures, host: PhotosHost, onOpen: OpenPhoto?, actions: MapActions, modifier: Modifier = Modifier,
  isOnTop: Boolean = true,
) {
  if (state.server.isOff) return TurnedOff(actions::back, modifier)
  val map = rememberMapState(at?.let { MapPosition(it, AT_ZOOM) })
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  var settings by rememberSaveable { mutableStateOf(false) }
  var here by remember { mutableStateOf<GeoPoint?>(null) }
  // Before the first time: from then on where it is stays the user's.
  var isPlaced by rememberSaveable { mutableStateOf(at != null) }
  val bounds = state.index?.bounds
  LaunchedEffect(bounds != null) {
    if (isPlaced || bounds == null) return@LaunchedEffect
    isPlaced = true
    map.fit(bounds)
  }
  val told by rememberUpdatedState(actions)
  LaunchedEffect(map) {
    snapshotFlow { map.visible?.let { it to (map.position?.zoom ?: 0.0) } }.filterNotNull().collect { (bounds, zoom) -> told.shows(bounds, zoom) }
  }
  val unknown = tr(S.map_cannot_get_user_location)
  val locating = rememberLocating(kit.whereabouts, kit.wasAsked, kit.onAsked) { found ->
    here = found ?: here
    if (found == null) scope.launch { messages.showSnackbar(unknown) } else map.moveTo(MapPosition(found, AT_ZOOM))
  }
  val markers = rememberMarkers(state, pictures, actions)
  val content = remember(markers, here) { MapContent(markers, here = here) }
  val frame = Frame(state, map, kit, content, onOpen, actions, locating, isOnTop) { settings = true }
  val shown = (state.photos as? PhotosState.Shown)?.photos
  Surface(modifier.fillMaxSize().testTag("map-page"), color = MaterialTheme.colorScheme.surface) {
    BoxWithConstraints {
      if (maxWidth >= WIDE) Beside(frame, shown, host, (maxWidth * .42f).coerceIn(320.dp, 420.dp)) else Below(frame, shown, host, maxHeight)
      ToastHost(messages, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing))
    }
  }
  if (settings) MapSettingsSheet(state.settings, actions::choose) { settings = false }
}

private class Frame(
  val state: MapPageState, val map: MapState, val kit: MapKit, val content: MapContent, val onOpen: OpenPhoto?, val actions: MapActions, val locating: Locating,
  val isOnTop: Boolean, val onSettings: () -> Unit,
)

/** Phones: a sheet over the map, that shows how many there are, and more when it is pulled up. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Below(frame: Frame, photos: ShownPhotos?, host: PhotosHost, height: Dp) {
  val sheet = rememberBottomSheetScaffoldState()
  val scope = rememberCoroutineScope()
  val peek = maxOf(height * .25f, 148.dp)
  OnBack(BackLayer.Details, sheet.bottomSheetState.currentValue == SheetValue.Expanded) { scope.launch { sheet.bottomSheetState.partialExpand() } }
  BottomSheetScaffold(
    sheetContent = {
      Column(Modifier.fillMaxWidth().height(height * .75f - HANDLE)) { List(frame, photos, host, Modifier.weight(1f)) }
    },
    scaffoldState = sheet, sheetPeekHeight = peek, sheetMaxWidth = Dp.Unspecified, containerColor = MaterialTheme.colorScheme.surface,
    sheetContainerColor = MaterialTheme.colorScheme.surface, sheetDragHandle = { BottomSheetDefaults.DragHandle() },
  ) { Map(frame, Modifier.fillMaxSize(), peek) }
}

/** Tablets and phones lying: a pane. */
@Composable
private fun Beside(frame: Frame, photos: ShownPhotos?, host: PhotosHost, width: Dp) {
  Row {
    Box(Modifier.weight(1f).fillMaxHeight()) { Map(frame, Modifier.fillMaxSize(), 0.dp) }
    Column(
      Modifier.width(width).fillMaxHeight()
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End)).padding(top = 12.dp),
    ) { List(frame, photos, host, Modifier.weight(1f)) }
  }
}

/** The photos in sight, which is also the map for who cannot see one. */
@Composable
private fun List(frame: Frame, photos: ShownPhotos?, host: PhotosHost, modifier: Modifier) {
  val grouping = rememberOverviewState()
  val count = photos?.snapshot?.size ?: 0
  Column(modifier) {
    Text(
      if (photos == null) "" else tr(S.map_assets_in_bounds, "count" to count),
      Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("map-count").semantics {
        heading()
        liveRegion = LiveRegionMode.Polite
      },
      style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
    Surface(Modifier.padding(horizontal = 16.dp, vertical = 10.dp).align(Alignment.CenterHorizontally), CircleShape, MaterialTheme.colorScheme.surfaceContainerHigh) {
      GroupingRow(grouping, Modifier.width(300.dp).height(48.dp))
    }
    val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues().calculateBottomPadding()
    Box(Modifier.weight(1f).fillMaxWidth()) {
      when {
        frame.state.photos is PhotosState.Failed -> Note(Icons.Warning, tr(S.failed_to_load_assets), "photos-failed", onRetry = frame.state.photos.retry)
        photos == null || photos.snapshot.size == 0 -> Unit
        else -> host.Photos(photos, grouping, frame.actions::details, bottom + 16.dp, Modifier.fillMaxSize())
      }
    }
  }
}

@Composable
private fun Map(frame: Frame, modifier: Modifier, sheet: Dp) {
  val state = frame.state
  val map = frame.map
  val scope = rememberCoroutineScope()
  val clusters by rememberUpdatedState(state.clusters)
  val index by rememberUpdatedState(state.index)
  val photos by rememberUpdatedState(state.photos)
  val open by rememberUpdatedState(frame.onOpen)
  val filter by rememberUpdatedState(state.settings.filter)
  val listener = remember(map, frame.actions) {
    object : MapListener {
      override fun onMarker(id: String) {
        val row = id.substringBefore(' ').toLongOrNull() ?: return
        val markers = index?.markers ?: return
        val cluster = clusters.firstOrNull { markers.row(it.newest).low == row } ?: return
        // Photos that nearer would never part (at one spot, or on a map as near as it goes) open as one would.
        val opens = cluster.count == 1 || cluster.bounds.let { it.south == it.north && it.west == it.east } || (map.position?.zoom ?: 0.0) >= MapState.DEEPEST
        if (opens && open != null) scope.launch { openPhoto(markers.row(cluster.newest), cluster) } else map.closer(cluster.at, cluster.bounds)
      }

      private suspend fun openPhoto(row: RowKey, cluster: MapCluster) {
        val photo: AssetRef = frame.actions.details(listOf(row)).firstOrNull()?.ref ?: return
        // One photo: among those in sight, where it is one of them. More: among themselves.
        val among = (photos as? PhotosState.Shown)?.photos?.scope?.takeIf { cluster.count == 1 } ?: TimelineScope.Map(cluster.bounds, filter)
        open?.open(photo, among)
      }
    }
  }
  val label = tr(S.map)
  val said = (state.photos as? PhotosState.Shown)?.let { tr(S.map_assets_in_bounds, "count" to it.photos.snapshot.size) }.orEmpty()
  val zoomIn = tr(S.map_zoom_in)
  val zoomOut = tr(S.map_zoom_out)
  Box(modifier) {
    Box(
      Modifier.fillMaxSize().testTag("map").semantics {
        contentDescription = label
        stateDescription = said
        customActions = listOf(
          zoomed(zoomIn, map, 1.0), zoomed(zoomOut, map, -1.0),
        )
      },
    ) {
      frame.kit.engine.Map(
        map, state.server.look(state.settings.isDark(isSystemInDarkTheme())), frame.content, listener, Modifier.fillMaxSize(), PaddingValues(bottom = sheet), frame.isOnTop,
      )
    }
    Over(frame, sheet)
  }
}

private fun zoomed(label: String, map: MapState, by: Double) = CustomAccessibilityAction(label) {
  map.zoomBy(by)
  true
}

@Composable
private fun BoxScope.Over(frame: Frame, sheet: Dp) {
  val map = frame.map
  val state = frame.state
  Row(
    Modifier.align(Alignment.TopCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
      .padding(horizontal = 14.dp, vertical = 10.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
  ) {
    FloatingButton(Icons.Back, tr(S.back), "back", onClick = frame.actions::back)
    Box(Modifier.weight(1f), Alignment.Center) {
      val text = when {
        state.index?.markers?.size == 0 -> tr(S.map_no_photos)
        map.ground == Ground.Missing -> tr(S.map_needs_connection)
        else -> null
      }
      if (text == null && !state.server.isOnline) Surface(Modifier.testTag("map-offline"), CircleShape, MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 4.dp) {
        Icon(Icons.CloudOff, tr(S.offline), Modifier.padding(10.dp).size(20.dp))
      }
      if (text != null) Surface(
        Modifier.testTag("map-note").semantics { liveRegion = LiveRegionMode.Polite }, MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 4.dp,
      ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
          if (map.ground == Ground.Missing && !state.server.isOnline) Icon(Icons.CloudOff, tr(S.offline), Modifier.size(18.dp))
          Text(text, style = MaterialTheme.typography.bodyMedium)
        }
      }
    }
    FloatingButton(Icons.Tune, tr(S.map_settings), "map-settings", onClick = frame.onSettings)
  }
  Column(
    Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.safeDrawing.only(if (sheet > 0.dp) WindowInsetsSides.End else WindowInsetsSides.End + WindowInsetsSides.Bottom))
      .padding(end = 14.dp, bottom = sheet + 14.dp),
    Arrangement.spacedBy(10.dp),
  ) {
    FloatingButton(PlacesIcons.Plus, tr(S.map_zoom_in), "zoom-in") { map.zoomBy(1.0) }
    FloatingButton(PlacesIcons.Minus, tr(S.map_zoom_out), "zoom-out") { map.zoomBy(-1.0) }
    FloatingButton(PlacesIcons.Here, tr(S.map_my_location), "my-location", enabled = !frame.locating.isBusy) { frame.locating.begin() }
  }
  Credits(map, Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 76.dp, bottom = sheet + 6.dp))
}

/** Who made the map, as their licenses ask. */
@Composable
internal fun Credits(map: MapState, modifier: Modifier = Modifier) {
  val credits = map.credits
  if (credits.isEmpty() || map.ground != Ground.Shown) return
  val text = remember(credits) {
    buildAnnotatedString {
      credits.forEachIndexed { i, credit ->
        if (i > 0) append(" ")
        val link = credit.link
        if (link == null) append(credit.name) else withLink(LinkAnnotation.Url(link)) { append(credit.name) }
      }
    }
  }
  // Folded to an "i" as on iOS, so the map stays in sight; a tap opens the names the licenses ask for.
  var open by rememberSaveable { mutableStateOf(false) }
  Row(modifier, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
    Icon(
      StatusIcons.Info, tr(S.info),
      Modifier.testTag("map-credits-toggle").clip(CircleShape).background(MaterialTheme.colorScheme.surface.copy(alpha = .8f))
        .clickable { open = !open }.padding(6.dp).size(18.dp),
      tint = MaterialTheme.colorScheme.onSurface,
    )
    if (open) Text(
      text, Modifier.testTag("map-credits").weight(1f, fill = false).clip(MaterialTheme.shapes.small)
        .background(MaterialTheme.colorScheme.surface.copy(alpha = .8f)).padding(horizontal = 6.dp, vertical = 2.dp),
      color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun TurnedOff(onBack: () -> Unit, modifier: Modifier) {
  LargePage(tr(S.map), onBack, modifier) { Note(PlacesIcons.Map, tr(S.map_turned_off), "map-off", Modifier.padding(top = largePageTop())) }
}

/** Their pictures go while the app is not on the screen. */
@Composable
private fun rememberMarkers(state: MapPageState, pictures: PlacePictures, actions: MapActions): List<MapMarker> {
  val density = LocalDensity.current.density
  val colors = MaterialTheme.colorScheme
  val locale = LocalStrings.current.locale.locale
  val board = remember(pictures, actions, density, colors.primary, colors.surface, locale) {
    MarkerBoard(MarkerPictures(density, locale, MarkerPictures.Colors(0xFFFFFFFF.toInt(), colors.primary.toArgb(), colors.onPrimary.toArgb())), pictures, actions::details)
  }
  var markers by remember { mutableStateOf(emptyList<MapMarker>()) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val index = state.index
  val clusters = state.clusters
  LaunchedEffect(board, index, clusters, lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      if (index == null) return@repeatOnLifecycle
      board.markers(index, clusters).collectLatest { markers = it }
    }
  }
  LaunchedEffect(lifecycle, board) {
    lifecycle.currentStateFlow.collect {
      if (!it.isAtLeast(Lifecycle.State.STARTED)) {
        board.clear()
        markers = emptyList()
      }
    }
  }
  return markers
}

private val WIDE = 720.dp
private val HANDLE = 48.dp
private const val AT_ZOOM = 12.0
