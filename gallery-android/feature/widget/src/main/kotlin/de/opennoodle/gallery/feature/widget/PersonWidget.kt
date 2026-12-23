package de.opennoodle.gallery.feature.widget

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.scale
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProviders
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Someone the viewer loves: their face, their newest photos, and their birthday when it is close (`specs/2026-12-15-native-widgets-design.md`,
 * "6. Person"), from the shelf alone. One layout per size, from one plan each; each photo is decoded once for both, and the small size's
 * blurred backdrop is made from the same picture.
 */
class PersonWidget : GlanceAppWidget() {
  override val stateDefinition: GlanceStateDefinition<*>? = null

  override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL, SMALL_ROOMY, MEDIUM))

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val widgets = widgetsOf(context)
    val widgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
    provideContent {
      if (widgets == null) {
        val launch = remember { context.packageManager.getLaunchIntentForPackage(context.packageName) }
        GlanceTheme { WidgetFrame(launch?.let { actionStartActivity(it) }) { StatusMessageView(null, null) } }
        return@provideContent
      }
      val session by widgets.session.collectAsState()
      val stored by widgets.store.state.collectAsState()
      val contents by widgets.shelf.contents.collectAsState()
      val theme by widgets.theme.collectAsState()
      val account = (session as? SessionState.Active)?.session?.account
      val source = account?.let { stored[widgetId]?.settings?.get(it.local)?.choice?.source }
      val shown = if (account == null) ShelfContents.SignedOut else contents.of(account.local)
      val now = remember(shown) { System.currentTimeMillis() }
      val plans = remember(source, shown, now) { FAMILIES.associateWith { PersonPlanner.plan(source, shown, it, now) } }
      val pictures by produceState(PersonPictures(), plans) {
        value = personPictures(plans, { ids -> widgets.cells(ids, CELL_DP) }) { plan -> plan.source?.let { source -> plan.face?.let { widgets.face(source, it, FACE_DP) } } }
      }
      val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GlanceTheme.colors else remember(theme.preset) { widgetColors(theme.preset) }
      PersonContent(plans.getValue(drawnFamily().takeIf { it == WidgetRefresher.SMALL } ?: WidgetRefresher.MEDIUM), widgets.strings(), colors, now, pictures) { link ->
        actionStartActivity(widgets.open(link?.let(::schemed)))
      }
    }
  }

  companion object {
    val SMALL = DpSize(110.dp, 110.dp)

    /** Two cells of most phones: still the small size, with room for the face beside the birthday's words. */
    val SMALL_ROOMY = DpSize(150.dp, 150.dp)
    val MEDIUM = DpSize(250.dp, 110.dp)

    /** A recent photo's side, at most: the medium size's height. */
    const val CELL_DP = 110

    /** The face's side, at most: the medium size's. */
    const val FACE_DP = 76

    private val FAMILIES = listOf(WidgetRefresher.SMALL, WidgetRefresher.MEDIUM)
  }
}

/** A person widget's pictures: the face, the recent photos by id, and the small size's backdrop, blurred. */
internal data class PersonPictures(val face: Bitmap? = null, val photos: Map<RemoteId, Bitmap> = emptyMap(), val backdrop: Bitmap? = null)

/**
 * The pictures of every size's plan, each once: the photos at [PersonWidget.CELL_DP], the backdrop blurred from its photo's picture, and
 * the face. [plans] by family; [cells] decodes some ids; [face] a plan's face.
 */
internal suspend fun personPictures(
  plans: Map<String, PersonPlan>, cells: suspend (Collection<RemoteId>) -> Map<RemoteId, Bitmap>, face: suspend (PersonPlan) -> Bitmap?,
): PersonPictures {
  val photos = cells(plans.values.flatMapTo(LinkedHashSet()) { it.photoIds() })
  val backdrop = plans.values.firstNotNullOfOrNull { it.backdrop }?.let { photos[it.id] }?.let(::blurred)
  return PersonPictures(plans.values.firstOrNull { it.face != null }?.let { face(it) }, photos, backdrop)
}

/** A person widget as drawn at the size it is drawn at. [link]: a tap that opens a link of the plan's, null for the app. */
@Composable
internal fun PersonContent(plan: PersonPlan, strings: Strings, colors: ColorProviders, now: Long, pictures: PersonPictures, link: (String?) -> Action) {
  GlanceTheme(colors) {
    WidgetFrame(link(plan.link)) {
      when {
        plan.message != null -> StatusMessageView(strings, plan.message)
        drawnFamily() == WidgetRefresher.SMALL -> if (plan.birthday != null) SmallBirthday(plan, strings, now, pictures) else Small(plan, strings, now, pictures)
        else -> Medium(plan, strings, now, pictures)
      }
    }
  }
}

/** The face on a blurred photo of them, the name and how many photos they are in. */
@Composable
private fun Small(plan: PersonPlan, strings: Strings, now: Long, pictures: PersonPictures) {
  val backdrop = pictures.backdrop
  if (backdrop != null) Image(ImageProvider(backdrop), null, GlanceModifier.fillMaxSize().semantics { testTag = "backdrop" }, ContentScale.Crop)
  else Box(GlanceModifier.fillMaxSize().background(GlanceTheme.colors.secondaryContainer)) {}
  Box(GlanceModifier.fillMaxSize().background(SCRIM)) {}
  Column(GlanceModifier.fillMaxSize().padding(6.dp), Alignment.CenterVertically, Alignment.CenterHorizontally) {
    Face(plan, pictures.face, 48.dp, ring = true)
    Spacer(GlanceModifier.height(4.dp))
    Text(plan.name.orEmpty(), GlanceModifier.semantics { testTag = "name" }, TextStyle(ON_PHOTO, type(14), FontWeight.Bold, textAlign = TextAlign.Center), maxLines = 1)
    plan.countText?.let { Text(it.text(strings, now), GlanceModifier.semantics { testTag = "count" }, TextStyle(ON_PHOTO_SOFT, type(12), textAlign = TextAlign.Center), maxLines = 1) }
  }
}

/**
 * "Birthday" with a present at the top; the face, "Mia turns 4" and "on Saturday" at the bottom, the face beside the words where there
 * is room (the mockup's), above them in two narrow cells, and left out with the largest type there.
 */
@Composable
private fun SmallBirthday(plan: PersonPlan, strings: Strings, now: Long, pictures: PersonPictures) {
  val birthday = checkNotNull(plan.birthday)
  val roomy = LocalSize.current.width >= PersonWidget.SMALL_ROOMY.width
  val largeType = LocalContext.current.resources.configuration.fontScale > 1.3f
  Column(GlanceModifier.fillMaxSize().padding(if (roomy) 14.dp else 10.dp)) {
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Image(ImageProvider(R.drawable.widget_gift), null, GlanceModifier.size(if (roomy) 16.dp else 14.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.primary))
      Spacer(GlanceModifier.width(6.dp))
      Text(
        strings.get(S.widget_person_birthday), GlanceModifier.defaultWeight().semantics { testTag = "header" },
        TextStyle(GlanceTheme.colors.primary, type(if (roomy) 13 else 12), FontWeight.Medium), maxLines = 1,
      )
    }
    Spacer(GlanceModifier.defaultWeight())
    val words = @Composable {
      birthday.title?.let { Text(it.text(strings, now), GlanceModifier.semantics { testTag = "title" }, TextStyle(GlanceTheme.colors.onSurface, type(14), FontWeight.Bold), maxLines = if (roomy) 2 else 1) }
      birthday.whenText?.let { Text(it.text(strings, now), GlanceModifier.semantics { testTag = "when" }, TextStyle(GlanceTheme.colors.onSurfaceVariant, type(12)), maxLines = 1) }
    }
    when {
      roomy -> Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Face(plan, pictures.face, 44.dp, ring = false)
        Spacer(GlanceModifier.width(10.dp))
        Column(GlanceModifier.defaultWeight()) { words() }
      }
      largeType -> words()
      else -> {
        Face(plan, pictures.face, 30.dp, ring = false)
        Spacer(GlanceModifier.height(4.dp))
        words()
      }
    }
  }
}

/** The face, the name, the birthday or the count, what is new this week, and two recent photos at the end. */
@Composable
private fun Medium(plan: PersonPlan, strings: Strings, now: Long, pictures: PersonPictures) {
  Row(GlanceModifier.fillMaxSize().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Face(plan, pictures.face, 72.dp, ring = false)
    Spacer(GlanceModifier.width(12.dp))
    Column(GlanceModifier.defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
      Text(plan.name.orEmpty(), GlanceModifier.semantics { testTag = "name" }, TextStyle(GlanceTheme.colors.onSurface, type(16), FontWeight.Bold), maxLines = 1)
      (plan.birthday?.line ?: plan.countText)?.let {
        Text(it.text(strings, now), GlanceModifier.semantics { testTag = "line" }, TextStyle(GlanceTheme.colors.onSurfaceVariant, type(12)), maxLines = 2)
      }
      plan.newText?.let {
        Spacer(GlanceModifier.height(4.dp))
        Text(it.text(strings, now), GlanceModifier.semantics { testTag = "new" }, TextStyle(GlanceTheme.colors.primary, type(12), FontWeight.Medium), maxLines = 1)
      }
    }
    plan.photos.orEmpty().forEach { photo ->
      Spacer(GlanceModifier.width(6.dp))
      val modifier = GlanceModifier.width(52.dp).fillMaxHeight().cornerRadius(10.dp).semantics { testTag = "photo" }
      val picture = pictures.photos[photo.id]
      if (picture == null) Box(modifier.background(GlanceTheme.colors.surfaceVariant)) {}
      else Image(ImageProvider(picture), null, modifier, ContentScale.Crop)
    }
  }
}

/** Their face in a circle, or their initial where there is no picture of it. */
@Composable
private fun Face(plan: PersonPlan, face: Bitmap?, side: Dp, ring: Boolean) {
  val name = plan.name.orEmpty()
  val outer = GlanceModifier.size(side).cornerRadius(side / 2).semantics {
    testTag = "face"
    contentDescription = name
  }
  // A thin light ring keeps the face apart from a photo behind it.
  val inner = if (ring) GlanceModifier.size(side - 4.dp).cornerRadius((side - 4.dp) / 2) else GlanceModifier.fillMaxSize()
  Box(if (ring) outer.background(ON_PHOTO_SOFT) else outer, Alignment.Center) {
    if (face != null) Image(ImageProvider(face), null, inner, ContentScale.Crop)
    else Box(inner.background(GlanceTheme.colors.secondaryContainer), Alignment.Center) {
      Text(
        name.trim().take(1).uppercase(), style = TextStyle(GlanceTheme.colors.onSecondaryContainer, type((side.value * .4f).roundToInt()), FontWeight.Bold), maxLines = 1,
      )
    }
  }
}

/** Under the name on a blurred photo: the face and the words stand out on any of them. */
private val SCRIM = ColorProvider(OnPhoto.scrim.copy(alpha = .3f))

/**
 * [picture] blurred, small: drawn stretched to the widget, which smooths it further. A few kilobytes whatever the widget's size, made
 * from the picture the medium size draws, so nothing is decoded for it.
 */
internal fun blurred(picture: Bitmap): Bitmap {
  val width = BLUR_SIDE
  val height = max(1, (picture.height * BLUR_SIDE / picture.width.toFloat()).roundToInt())
  val small = picture.scale(width, height)
  val pixels = IntArray(width * height)
  small.getPixels(pixels, 0, width, 0, 0, width, height)
  if (small !== picture) small.recycle()
  repeat(BLUR_PASSES) {
    boxBlur(pixels, width, height, horizontal = true)
    boxBlur(pixels, width, height, horizontal = false)
  }
  return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

/** One pass of a box blur of [BLUR_RADIUS] along rows or columns; edges repeat. */
private fun boxBlur(pixels: IntArray, width: Int, height: Int, horizontal: Boolean) {
  val lines = if (horizontal) height else width
  val length = if (horizontal) width else height
  val line = IntArray(length)
  for (at in 0 until lines) {
    fun index(i: Int) = if (horizontal) at * width + i else i * width + at
    for (i in 0 until length) line[i] = pixels[index(i)]
    for (i in 0 until length) {
      var a = 0
      var r = 0
      var g = 0
      var b = 0
      for (k in -BLUR_RADIUS..BLUR_RADIUS) {
        val p = line[(i + k).coerceIn(0, length - 1)]
        a += p ushr 24
        r += (p shr 16) and 0xFF
        g += (p shr 8) and 0xFF
        b += p and 0xFF
      }
      val n = 2 * BLUR_RADIUS + 1
      pixels[index(i)] = ((a / n) shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
    }
  }
}

private const val BLUR_SIDE = 32
private const val BLUR_RADIUS = 2
private const val BLUR_PASSES = 2
