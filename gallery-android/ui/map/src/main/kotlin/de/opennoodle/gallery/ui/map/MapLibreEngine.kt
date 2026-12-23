package de.opennoodle.gallery.ui.map

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.view.View
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.snapshotter.MapSnapshotter
import org.maplibre.android.storage.FileSource
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Maps by MapLibre (BSD: it draws the server's styles, with no key and no Google services). Nothing of it is loaded before the first map. Tiles
 * it kept lie in [folder]: what somebody looked at, so it goes with their session.
 */
class MapLibreEngine(context: Context, private val folder: File, userAgent: String) : MapEngine {
  private val app = context.applicationContext
  private val http: Call.Factory by lazy { tileClient(userAgent) }
  private var isReady = false

  /** Main thread. False where its library does not load. */
  private fun prepare(): Boolean {
    if (isReady) return true
    return try {
      folder.mkdirs()
      MapLibre.getInstance(app)
      HttpRequestUtil.setOkHttpClient(http)
      HttpRequestUtil.setLogEnabled(false)
      FileSource.setResourcesCachePath(folder.path, object : FileSource.ResourcesCachePathChangeCallback {
        override fun onSuccess(path: String) = Unit
        override fun onError(message: String) = Unit
      })
      isReady = true
      true
    } catch (_: UnsatisfiedLinkError) {
      false
    }
  }

  @Composable
  override fun Map(state: MapState, look: MapLook, content: MapContent, listener: MapListener, modifier: Modifier, room: PaddingValues, isActive: Boolean) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val policy = LocalMotionPolicy.current
    val heard by rememberUpdatedState(listener)
    val shown = remember(context, state) { if (prepare()) Shown(context, state, look) { heard } else null }
    if (shown == null) {
      SideEffect { state.ground = Ground.Missing }
      return
    }
    DisposableEffect(shown, lifecycle) {
      val observer = LifecycleEventObserver { _, _ -> shown.follow(lifecycle.currentState) }
      lifecycle.addObserver(observer)
      onDispose {
        lifecycle.removeObserver(observer)
        shown.end()
      }
    }
    AndroidView({ shown.view }, modifier)
    SideEffect {
      shown.setActive(isActive)
      shown.setRoom(room, density, direction)
      shown.setLook(look)
      shown.setContent(content)
    }
    // Asked for by state, which a side effect would not see change.
    LaunchedEffect(shown, state.wanted, shown.map) { shown.go(policy.reduced) }
  }

  override suspend fun picture(look: MapLook, position: MapPosition, width: Int, height: Int, density: Float): ImageBitmap? {
    val style = look.style ?: return null
    if (width <= 0 || height <= 0) return null
    return withContext(Dispatchers.Main.immediate) {
      if (!prepare()) return@withContext null
      suspendCancellableCoroutine<ImageBitmap?> { waiting ->
        val options = MapSnapshotter.Options(width, height).withPixelRatio(density).withLogo(false).withAttribution(true)
          .withStyleBuilder(Style.Builder().fromUri(style)).withCameraPosition(position.camera())
        val snapshotter = MapSnapshotter(app, options)
        snapshotter.start({ if (waiting.isActive) waiting.resume(it.bitmap.asImageBitmap()) }, { if (waiting.isActive) waiting.resume(null) })
        waiting.invokeOnCancellation { view(snapshotter::cancel) }
      }
    }
  }

  private fun view(run: () -> Unit) {
    app.mainExecutor.execute(run)
  }

  override suspend fun clear() {
    val open = withContext(Dispatchers.Main.immediate) { isReady }
    if (open) {
      withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine<Unit> { waiting ->
          // Also tiles in use are fetched anew.
          OfflineManager.getInstance(app).clearAmbientCache(object : OfflineManager.FileSourceCallback {
            override fun onSuccess() = done()
            override fun onError(message: String) = done()
            private fun done() {
              if (waiting.isActive) waiting.resume(Unit)
            }
          })
        }
      }
    } else {
      withContext(Dispatchers.IO) { folder.deleteRecursively() }
    }
  }

  /** One map on a screen. */
  private class Shown(private val context: Context, private val state: MapState, look: MapLook, private val listener: () -> MapListener) {
    private var isActive = true
    var map: MapLibreMap? by mutableStateOf(null)
      private set
    private var look: MapLook? = null
    private var content = MapContent()
    private var style: Style? = null
    private val images = HashSet<String>()
    private var room = IntArray(4)
    private val density = context.resources.displayMetrics.density
    private var started = Lifecycle.State.CREATED
    private var ended = false

    val view = MapView(
      context,
      MapLibreMapOptions.createFromAttributes(context)
        // A surface of its own does not move, fade and shrink with its page.
        .textureMode(true).translucentTextureSurface(false).compassEnabled(false).logoEnabled(false).attributionEnabled(false).rotateGesturesEnabled(false)
        .tiltGesturesEnabled(false).minZoomPreference(0.0).maxZoomPreference(MapState.DEEPEST).foregroundLoadColor(look.ground)
        .apply { state.position?.let { camera(it.camera()) } },
    ).apply {
      // The page says what there is.
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
      setBackgroundColor(look.ground)
      onCreate(null)
      addOnDidFailLoadingMapListener { if (!ended) missing() }
      addOnDidBecomeIdleListener { if (!ended) credit() }
      getMapAsync {
        // Its own words for who cannot see it would be English, and are the page's to say.
        contentDescription = null
        if (!ended) begin(it)
      }
    }

    private fun begin(map: MapLibreMap) {
      this.map = map
      map.addOnCameraIdleListener { tell() }
      map.addOnMapClickListener { at ->
        val found = markerAt(map.projection.toScreenLocation(at))
        if (found != null) listener().onMarker(found) else listener().onTap(GeoPoint.of(at.latitude, at.longitude))
        true
      }
      applyRoom()
      look?.let { load(it) }
      tell()
    }

    private fun tell() {
      val map = map ?: return
      if (!isActive || ended || view.width == 0) return
      val target = map.cameraPosition.target ?: return
      val bounds = map.projection.getVisibleRegion(false).latLngBounds
      state.position = MapPosition(GeoPoint.of(target.latitude, target.longitude), map.cameraPosition.zoom)
      state.visible = GeoBounds.shown(bounds.latitudeSouth, bounds.longitudeWest, bounds.latitudeNorth, bounds.longitudeEast)
    }

    private fun markerAt(point: PointF): String? {
      val map = map ?: return null
      val reach = REACH * density
      val box = RectF(point.x - reach, point.y - reach, point.x + reach, point.y + reach)
      return map.queryRenderedFeatures(box, MARKERS).firstOrNull()?.getStringProperty(ID)
    }

    fun follow(now: Lifecycle.State) {
      if (ended) return
      val to = minOf(now, Lifecycle.State.RESUMED)
      if (to.isAtLeast(Lifecycle.State.STARTED) && !started.isAtLeast(Lifecycle.State.STARTED)) view.onStart()
      if (to.isAtLeast(Lifecycle.State.RESUMED) && !started.isAtLeast(Lifecycle.State.RESUMED)) view.onResume()
      if (!to.isAtLeast(Lifecycle.State.RESUMED) && started.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
      if (!to.isAtLeast(Lifecycle.State.STARTED) && started.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
      started = to
    }

    fun end() {
      if (ended) return
      follow(Lifecycle.State.CREATED)
      ended = true
      view.onDestroy()
      map = null
    }

    fun setRoom(around: PaddingValues, density: Density, direction: LayoutDirection) {
      val now = with(density) {
        intArrayOf(around.calculateLeftPadding(direction).roundToPx(), around.calculateTopPadding().roundToPx(), around.calculateRightPadding(direction).roundToPx(), around.calculateBottomPadding().roundToPx())
      }
      if (now.contentEquals(room)) return
      room = now
      applyRoom()
    }

    private fun applyRoom() {
      val map = map ?: return
      map.moveCamera(CameraUpdateFactory.paddingTo(room[0].toDouble(), room[1].toDouble(), room[2].toDouble(), room[3].toDouble()))
      tell()
    }

    /** What was moved under another page is told when that is gone. */
    fun setActive(now: Boolean) {
      val back = now && !isActive
      isActive = now
      if (back) tell()
    }

    fun setLook(to: MapLook) {
      if (to == look) return
      look = to
      view.setBackgroundColor(to.ground)
      if (map != null) load(to)
    }

    private fun load(look: MapLook) {
      val map = map ?: return
      style = null
      state.ground = Ground.Loading
      if (look.style == null) return missing()
      map.setStyle(Style.Builder().fromUri(look.style)) { loaded ->
        if (!ended && this.look == look) {
          state.ground = Ground.Shown
          dress(loaded)
        }
      }
    }

    /** Photos on a plain ground. */
    private fun missing() {
      val map = map ?: return
      val look = look ?: return
      // A tile that fails says so here too.
      if (state.ground == Ground.Missing || style != null) return
      state.ground = Ground.Missing
      state.credits = emptyList()
      map.setStyle(Style.Builder().fromJson(plain(look.ground))) { if (!ended) dress(it) }
    }

    private fun dress(loaded: Style) {
      style = loaded
      images.clear()
      loaded.addSource(GeoJsonSource(HERE))
      loaded.addSource(GeoJsonSource(MARKERS))
      loaded.addSource(GeoJsonSource(PIN))
      loaded.addImage(PIN, pin(density))
      loaded.addLayer(
        CircleLayer(HERE, HERE).withProperties(
          PropertyFactory.circleRadius(8f), PropertyFactory.circleColor(0xFF1A73E8.toInt()), PropertyFactory.circleStrokeColor(0xFFFFFFFF.toInt()),
          PropertyFactory.circleStrokeWidth(3f),
        ),
      )
      loaded.addLayer(
        SymbolLayer(MARKERS, MARKERS).withProperties(
          PropertyFactory.iconImage(Expression.get(ID)), PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
          PropertyFactory.symbolZOrder(Property.SYMBOL_Z_ORDER_VIEWPORT_Y),
        ),
      )
      loaded.addLayer(
        SymbolLayer(PIN, PIN).withProperties(
          PropertyFactory.iconImage(PIN), PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM), PropertyFactory.iconAllowOverlap(true),
          PropertyFactory.iconIgnorePlacement(true),
        ),
      )
      show(MapContent(), content)
      credit()
    }

    fun setContent(to: MapContent) {
      if (to === content) return
      val before = content
      content = to
      if (style != null) show(before, to)
    }

    private fun show(before: MapContent, now: MapContent) {
      val style = style ?: return
      if (before.pin != now.pin) style.getSourceAs<GeoJsonSource>(PIN)?.setGeoJson(points(listOfNotNull(now.pin)))
      if (before.here != now.here) style.getSourceAs<GeoJsonSource>(HERE)?.setGeoJson(points(listOfNotNull(now.here)))
      if (before.markers === now.markers) return
      val wanted = now.markers.associateBy { it.id }
      for (gone in images - wanted.keys) style.removeImage(gone)
      images.retainAll(wanted.keys)
      val new = wanted.filterKeys { it !in images }
      if (new.isNotEmpty()) style.addImagesAsync(HashMap(new.mapValues { it.value.picture }))
      images += new.keys
      style.getSourceAs<GeoJsonSource>(MARKERS)?.setGeoJson(
        FeatureCollection.fromFeatures(
          now.markers.map { marker ->
            Feature.fromGeometry(Point.fromLngLat(marker.at.longitude, marker.at.latitude)).apply { addStringProperty(ID, marker.id) }
          },
        ),
      )
    }

    private fun points(points: List<GeoPoint>) = FeatureCollection.fromFeatures(points.map { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)) })

    private fun credit() {
      val style = style ?: return
      if (state.ground == Ground.Shown) state.credits = Credit.of(style.sources.map { it.attribution })
    }

    fun go(reduced: Boolean) {
      val map = map ?: return
      val move = state.wanted ?: return
      if (view.width == 0) {
        view.post { if (!ended && state.wanted == move) go(reduced) }
        return
      }
      state.wanted = null
      val edge = (EDGE * density).roundToInt()
      val update = when (move) {
        is MapState.Move.To -> CameraUpdateFactory.newCameraPosition(move.position.camera())
        is MapState.Move.Fit -> {
          val bounds = move.bounds
          if (bounds.south == bounds.north && bounds.west == bounds.east) {
            CameraUpdateFactory.newLatLngZoom(LatLng(bounds.south, bounds.west), minOf(move.nearest, maxOf(map.cameraPosition.zoom, CLOSE)))
          } else {
            val around = LatLngBounds.from(bounds.north, if (bounds.crossesDateLine) bounds.east + 360 else bounds.east, bounds.south, bounds.west)
            val camera = map.getCameraForLatLngBounds(around, intArrayOf(edge, edge, edge, edge)) ?: return
            CameraUpdateFactory.newLatLngZoom(camera.target ?: return, minOf(move.nearest, camera.zoom))
          }
        }
        is MapState.Move.Closer -> {
          val bounds = move.bounds
          // Photos at one spot have no size to fit: a step nearer is all there is.
          val fit = if (bounds.south == bounds.north && bounds.west == bounds.east) null else {
            val around = LatLngBounds.from(bounds.north, if (bounds.crossesDateLine) bounds.east + 360 else bounds.east, bounds.south, bounds.west)
            map.getCameraForLatLngBounds(around, intArrayOf(edge, edge, edge, edge))?.zoom
          }
          CameraUpdateFactory.newLatLngZoom(LatLng(move.at.latitude, move.at.longitude), maxOf(move.least, MapState.closerZoom(map.cameraPosition.zoom, fit)))
        }
      }
      if (reduced) map.moveCamera(update) else map.animateCamera(update, Duration.Burst.millis)
    }
  }

  private companion object {
    const val MARKERS = "gallery-markers"
    const val PIN = "gallery-pin"
    const val HERE = "gallery-here"
    const val ID = "id"

    /** In dp, around a finger. */
    const val REACH = 10f

    /** In dp, around what is to be seen. */
    const val EDGE = 56f

    /** How near one place is looked at. */
    const val CLOSE = 12.0

    fun MapPosition.camera(): CameraPosition = CameraPosition.Builder().target(LatLng(at.latitude, at.longitude)).zoom(zoom).build()

    fun plain(ground: Int) = String.format(
      Locale.ROOT, """{"version":8,"sources":{},"layers":[{"id":"ground","type":"background","paint":{"background-color":"#%06X"}}]}""", ground and 0xFFFFFF,
    )

    fun pin(density: Float): Bitmap {
      val width = (30 * density).roundToInt()
      val height = (40 * density).roundToInt()
      val out = createBitmap(width, height)
      val canvas = Canvas(out)
      val paint = Paint(Paint.ANTI_ALIAS_FLAG)
      val middle = width / 2f
      val radius = 13 * density
      val path = Path().apply {
        addCircle(middle, radius + density, radius, Path.Direction.CW)
        val tip = Path().apply {
          moveTo(middle - radius * .86f, radius * 1.5f + density)
          lineTo(middle, height.toFloat())
          lineTo(middle + radius * .86f, radius * 1.5f + density)
          close()
        }
        op(tip, Path.Op.UNION)
      }
      paint.color = 0xFFD93025.toInt()
      canvas.drawPath(path, paint)
      paint.color = 0xFFFFFFFF.toInt()
      canvas.drawCircle(middle, radius + density, 5 * density, paint)
      return out
    }
  }
}
