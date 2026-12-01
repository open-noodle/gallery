package de.opennoodle.gallery.proto

import android.graphics.RectF
import android.os.Bundle
import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    val demo = intent.getBooleanExtra("demo", false)
    val stress = intent.getBooleanExtra("stress", false)
    val zoom = intent.getIntExtra("zoom", -1)
    val bench = intent.getBooleanExtra("bench", false)
    setContent {
      val context = LocalContext.current
      val dark = isSystemInDarkTheme()
      LaunchedEffect(dark) { WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !dark }
      val scheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
      MaterialTheme(colorScheme = scheme) {
        Surface(Modifier.fillMaxSize()) {
          var session by remember { mutableStateOf<Pair<Api, Library>?>(null) }
          val s = session
          if (s == null) Login(demo) { a, l -> session = a to l } else Photos(s.first, s.second, stress, bench, zoom)
        }
      }
    }
  }
}

@Composable
fun Login(auto: Boolean, done: (Api, Library) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var server by remember { mutableStateOf("") }
  var key by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }

  fun go(demo: Boolean) {
    busy = true
    error = null
    scope.launch {
      try {
        val api = Api(context, if (demo) "https://demo.opennoodle.de" else server)
        if (demo) api.demoLogin() else api.apiKey(key)
        val lib = api.library()
        if (lib.size == 0) error("This library has no photos")
        done(api, lib)
      } catch (e: Exception) {
        error = e.message ?: e.toString()
        busy = false
      }
    }
  }
  LaunchedEffect(Unit) { if (auto) go(true) }

  Column(
    Modifier.fillMaxSize().safeDrawingPadding().padding(28.dp),
    Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
    Alignment.CenterHorizontally,
  ) {
    Text("Gallery", style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
    Text("Native Android prototype", color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(12.dp))
    if (busy) {
      CircularProgressIndicator()
    } else {
      Button({ go(true) }, Modifier.fillMaxWidth().height(56.dp)) { Text("Open the demo library") }
      OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth(), label = { Text("Your server URL") }, singleLine = true)
      OutlinedTextField(
        key, { key = it }, Modifier.fillMaxWidth(), label = { Text("API key") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
      )
      FilledTonalButton({ go(false) }, Modifier.fillMaxWidth().height(56.dp), enabled = server.isNotBlank() && key.isNotBlank()) { Text("Connect") }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
  }
}

@Composable
fun Photos(api: Api, source: Library, startStress: Boolean, bench: Boolean, zoom: Int) {
  val scope = rememberCoroutineScope()
  var lib by remember { mutableStateOf(source) }
  val thumbs = remember(lib) { Thumbs(api, lib) }
  var view by remember { mutableStateOf<TimelineView?>(null) }
  val pages = remember(lib) { Pages(api, lib) { view?.postInvalidateOnAnimation() } }
  DisposableEffect(thumbs) {
    onDispose {
      thumbs.close()
      pages.close()
    }
  }
  var top by remember { mutableIntStateOf(0) }
  var mode by remember { mutableIntStateOf(2) } // 0 years, 1 months, 2 all
  val depth = remember { Animatable(2f) }
  val yearColumns = remember { mutableIntStateOf(0) } // 0: whatever suits the width
  val monthColumns = remember { mutableIntStateOf(1) }
  var focus by remember { mutableStateOf(Offset.Unspecified) }
  val periods = remember(lib) { Periods(lib) }
  val covers = remember(lib) { Covers(api, lib) }
  var chrome by remember { mutableStateOf(true) }
  var selection by remember { mutableIntStateOf(0) }
  var open by remember { mutableStateOf<Pair<Int, RectF>?>(null) }
  var menu by remember { mutableStateOf(false) }
  var fps by remember { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  val density = LocalDensity.current
  val bars = WindowInsets.safeDrawing
  val insetTop = bars.getTop(density).toFloat()
  val insetBottom = bars.getBottom(density).toFloat()

  fun stress() {
    scope.launch { lib = withContext(Dispatchers.Default) { source.inflate(200_000) } }
  }
  LaunchedEffect(Unit) { if (startStress) stress() }

  // Years, Months and All are stacked by depth. Going in, the view above swells past you and fades.
  fun go(to: Int, at: Offset = Offset.Unspecified) {
    if (to == mode) return
    focus = at
    mode = to
    if (to == 2) view?.jumpTo(top)
    scope.launch { depth.animateTo(to.toFloat(), spring(.9f, 260f)) }
  }

  Box(Modifier.fillMaxSize().background(colors.surface)) {
    AndroidView(
      { TimelineView(it).also { v -> view = v } },
      Modifier.fillMaxSize().graphicsLayer { sink(depth.value - 2f, focus) },
      update = { v ->
        v.ink = colors.onSurface.toArgb()
        v.surface = colors.surface.toArgb()
        v.accent = colors.primary.toArgb()
        v.onAccent = colors.onPrimary.toArgb()
        v.onTop = { if (mode == 2) top = it }
        v.onChrome = { chrome = it }
        v.onSelection = { selection = it }
        v.onOpen = { i, r ->
          v.hidden = i
          open = i to r
        }
        if (v.insetTop != insetTop || v.insetBottom != insetBottom) {
          v.insetTop = insetTop
          v.insetBottom = insetBottom
          v.relayout()
        }
        v.invalidate()
      },
    )
    LaunchedEffect(view, thumbs) {
      while (view?.width == 0) delay(8)
      top = 0
      view?.setData(lib, thumbs, pages)
      if (zoom in 0..5) view?.zoomTo(zoom)
    }
    val activity = LocalActivity.current
    if (bench) LaunchedEffect(view) { view?.let { v -> Bench(activity!!, v) { m -> go(m) }.run() } }
    val pad = with(density) { PaddingValues(start = 12.dp, end = 12.dp, top = insetTop.toDp() + 92.dp, bottom = insetBottom.toDp() + 96.dp) }
    for (d in 1 downTo 0) {
      val seen by remember(d) { derivedStateOf { mode == d || kotlin.math.abs(depth.value - d) < .995f } }
      if (seen) key(d, lib) {
        Box(Modifier.fillMaxSize().graphicsLayer { sink(depth.value - d, focus) }) {
          if (d == 0) YearsView(periods, covers, yearColumns, { top }, mode == 0, pad, { top = it }) { i, at ->
            top = i
            go(1, at)
          } else MonthsView(periods, covers, monthColumns, { top }, mode == 1, pad, { top = it }) { i, at ->
            top = i
            go(2, at)
          }
        }
      }
    }

    // Header: the title rolls in the direction you scroll.
    // At most eight changes a second, so a fast scrub does not pile up title animations.
    var month by remember(lib) { mutableIntStateOf(lib.month[0]) }
    LaunchedEffect(lib) {
      snapshotFlow { lib.month[top.coerceIn(0, lib.size - 1)] }.conflate().collect {
        month = it
        delay(120)
      }
    }
    val shownKey = when (mode) {
      0 -> Int.MAX_VALUE
      1 -> month / 12
      else -> month
    }
    Box(
      Modifier.fillMaxWidth().height(with(density) { insetTop.toDp() } + 104.dp)
        .background(Brush.verticalGradient(0f to colors.surface, .72f to colors.surface.copy(alpha = .985f), 1f to Color.Transparent)),
    )
    Row(Modifier.statusBarsPadding().padding(start = 18.dp, end = 8.dp, top = 8.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        val roll = spring<IntOffset>(.8f, 500f)
        AnimatedContent(
          mode to shownKey,
          transitionSpec = {
            val up = targetState.second < initialState.second
            (slideInVertically(roll) { if (up) it else -it } + fadeIn()) togetherWith (slideOutVertically(roll) { if (up) -it else it } + fadeOut())
          },
          label = "title",
        ) { (m, k) ->
          Text(
            when (m) {
              0 -> "Years"
              1 -> "$k"
              else -> Month.of(k % 12 + 1).getDisplayName(TextStyle.FULL, Locale.getDefault())
            },
            fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.5).sp,
          )
        }
        Text(
          when (mode) {
            0 -> "%,d photos since %d".format(lib.size, lib.month[lib.size - 1] / 12)
            1 -> "Months"
            else -> "${month / 12}"
          },
          color = colors.onSurfaceVariant, fontWeight = FontWeight.Medium,
        )
      }
      Box {
        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Options") }
        DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp)) {
          DropdownMenuItem({ Text("Library: ${source.size} photos") }, {
            menu = false
            lib = source
          })
          DropdownMenuItem({ Text("Scale test: 200,000 photos") }, {
            menu = false
            stress()
          })
          DropdownMenuItem({ Text(if (fps) "Hide frame times" else "Show frame times") }, {
            menu = false
            fps = !fps
          })
        }
      }
    }
    if (fps) FrameMeter(Modifier.align(Alignment.TopCenter).statusBarsPadding())

    AnimatedVisibility(
      (chrome || mode != 2) && selection == 0,
      Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
      enter = slideInVertically(spring(.7f, 420f)) { it * 2 } + fadeIn(),
      exit = slideOutVertically(spring(1f, 500f)) { it * 2 } + fadeOut(),
    ) { ModePill(mode) { go(it) } }

    AnimatedVisibility(
      selection > 0,
      Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
      enter = slideInVertically(spring(.65f, 420f)) { it * 2 } + fadeIn(),
      exit = slideOutVertically { it * 2 } + fadeOut(),
    ) {
      Surface(shape = CircleShape, color = colors.primaryContainer, shadowElevation = 8.dp) {
        Row(Modifier.padding(start = 24.dp, end = 6.dp).height(60.dp), verticalAlignment = Alignment.CenterVertically) {
          Text("$selection selected", fontWeight = FontWeight.SemiBold)
          Spacer(Modifier.width(8.dp))
          IconButton({ view?.clearSelection() }) { Icon(Icons.Default.Close, "Clear selection") }
        }
      }
    }
    BackHandler(selection > 0 && open == null) { view?.clearSelection() }

    open?.let { (i, r) ->
      key(i) {
        Viewer(api, lib, thumbs, i, r, view!!) {
          view?.hidden = -1
          open = null
        }
      }
    }
  }
}

@Composable
fun ModePill(current: Int, set: (Int) -> Unit) {
  val colors = MaterialTheme.colorScheme
  val names = listOf("Years", "Months", "All")
  val item = 92.dp
  val x by animateDpAsState(item * current, spring(.62f, Spring.StiffnessMediumLow), label = "pill")
  Surface(shape = CircleShape, color = colors.surfaceContainerHigh, shadowElevation = 10.dp) {
    Box(Modifier.padding(6.dp).height(48.dp)) {
      Box(Modifier.offset { IntOffset(x.roundToPx(), 0) }.width(item).fillMaxHeight().background(colors.primary, CircleShape))
      Row {
        names.forEachIndexed { k, n ->
          val on by animateFloatAsState(if (k == current) 1f else 0f, label = "on")
          Box(
            Modifier.width(item).fillMaxHeight()
              .clickable(remember { MutableInteractionSource() }, null) { set(k) }
              .graphicsLayer {
                scaleX = 1f + .05f * on
                scaleY = 1f + .05f * on
              },
            Alignment.Center,
          ) { Text(n, color = lerp(colors.onSurfaceVariant, colors.onPrimary, on), fontWeight = FontWeight.SemiBold) }
        }
      }
    }
  }
}

/** delta > 0: we are past this layer, it swells and fades. delta < 0: it waits slightly smaller underneath. */
private fun GraphicsLayerScope.sink(delta: Float, focus: Offset) {
  if (focus != Offset.Unspecified && size.width > 0f) transformOrigin = TransformOrigin(focus.x / size.width, focus.y / size.height)
  val s = if (delta > 0f) 1f + .7f * delta else 1f + .12f * delta
  scaleX = s
  scaleY = s
  // Fully covered by the layer above: do not draw it at all.
  alpha = if (delta > 0f) (1f - delta * 1.25f).coerceIn(0f, 1f) else if (delta < -.995f) 0f else 1f
}

@Composable
fun FrameMeter(modifier: Modifier) {
  var text by remember { mutableStateOf("") }
  DisposableEffect(Unit) {
    val ch = Choreographer.getInstance()
    var last = 0L
    var since = 0L
    var n = 0
    var worst = 0L
    val cb = object : Choreographer.FrameCallback {
      override fun doFrame(frameTimeNanos: Long) {
        val t = frameTimeNanos
        if (last != 0L) {
          n++
          worst = maxOf(worst, t - last)
        }
        last = t
        if (t - since > 500_000_000L) {
          if (since != 0L) text = "%.0f fps · worst %.1f ms".format(n * 1e9 / (t - since), worst / 1e6)
          since = t
          n = 0
          worst = 0
        }
        ch.postFrameCallback(this)
      }
    }
    ch.postFrameCallback(cb)
    onDispose { ch.removeFrameCallback(cb) }
  }
  Surface(modifier, shape = CircleShape, color = Color.Black.copy(alpha = .75f)) {
    Text(text, Modifier.padding(horizontal = 12.dp, vertical = 5.dp), color = Color.White, fontSize = 12.sp)
  }
}
