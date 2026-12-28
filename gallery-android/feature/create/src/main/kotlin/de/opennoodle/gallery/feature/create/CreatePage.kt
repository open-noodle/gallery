package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.core.model.create.DescribedKind
import de.opennoodle.gallery.core.model.create.DescribedPart
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LibraryRow
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy

/** The Library's way to Create. */
fun createRows() = LibraryRows { listOf(LibraryRow("library:create", Route.Create, tr(S.create)) { Icon(CreateIcons.Wand, null, tint = MaterialTheme.colorScheme.primary) }) }

/** Create, with the state of its page. [open] shows the collage maker, [openPhotos] the Photos tab, where photos are picked. */
@Composable
fun CreatePage(ports: CreatePorts, open: (Route) -> Unit, openPhotos: () -> Unit, onBack: () -> Unit, creations: CreationsModel? = null) {
  val scope = rememberCoroutineScope()
  val strings by rememberUpdatedState(LocalStrings.current)
  val language = remember { { strings.locale.tag } }
  val model = rememberSaveable(ports, saver = remember(ports) { CreateModel.saver(scope, ports, language) }) { CreateModel(scope, ports, language) }
  LaunchedEffect(model) { model.follow() }
  CreatePage(model, open, openPhotos, onBack, creations)
}

@Composable
internal fun CreatePage(model: CreateModel, open: (Route) -> Unit, openPhotos: () -> Unit, onBack: () -> Unit, creations: CreationsModel? = null) {
  FormPage(Modifier.testTag("create"), tr(S.create), onBack) {
    if (model.films.isNotEmpty()) FilmList(model.films, open)
    Describe(model, open)
    if (model.moments.isNotEmpty()) Moments(model, open)
    Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp)) {
      Heading(S.create_pick)
      Hint(if (model.hasFilms) S.create_pick_hint_film else S.create_pick_hint)
      SecondButton(tr(S.photos), openPhotos, Modifier.testTag("create-pick"), icon = Icons.Photos, fill = false)
    }
    // Only a server that has them.
    if (creations?.isLoaded == true) Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp)) {
      Heading(S.creations)
      Hint(S.creations_hint)
      SecondButton(tr(S.creations), { open(Route.Creations()) }, Modifier.testTag("create-creations"), icon = CreateIcons.Wand, fill = false)
    }
  }
}

@Composable
private fun Heading(text: StringKey) = Text(tr(text), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)

@Composable
private fun Hint(text: StringKey) = Text(tr(text), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun Describe(model: CreateModel, open: (Route) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
  val keyboard = LocalSoftwareKeyboardController.current
  fun find() {
    keyboard?.hide()
    model.find()
  }
  Heading(S.create_describe)
  Hint(S.create_describe_hint)
  OutlinedTextField(
    model.text,
    {
      // A field of several lines takes a hardware keyboard's Return as a new one.
      model.text = it.replace('\n', ' ')
      if ('\n' in it) find()
    },
    Modifier.fillMaxWidth().testTag("create-text"), label = { Text(tr(S.create_describe)) }, placeholder = { Text(tr(S.create_describe_example)) }, maxLines = 4,
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { find() }),
  )
  MainButton(tr(S.create_describe_find), ::find, Modifier.testTag("create-find"), enabled = model.canFind, busy = model.isFinding, icon = Icons.Search)
  model.problem?.let { Problem(tr(it), Modifier.testTag("create-problem")) }
  model.found?.let { Found(model, it, open) }
}

/** What the server understood, and the photos it found. */
@Composable
private fun Found(model: CreateModel, found: Described, open: (Route) -> Unit) {
  if (found.parts.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    for (part in found.parts) Understood(part)
  }
  for (part in model.unclear) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(tr(S.create_describe_which, "name" to part.text), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      for (name in part.options) SecondButton(name, { model.choose(name, part) }, Modifier.testTag("create-person"), fill = false, small = true)
    }
  }
  if (found.photos.isNotEmpty()) BoxWithConstraints(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clearAndSetSemantics {}) {
    val columns = (maxWidth / 57.dp).toInt().coerceAtLeast(4)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
      for (row in found.photos.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        for (photo in row) CreatePicture(model.ports, photo, CreatePictureSize.Small, Modifier.weight(1f).aspectRatio(1f))
        repeat(columns - row.size) { Box(Modifier.weight(1f)) }
      }
    }
  }
  val collage = model.collage
  if (collage != null) {
    MainButton(tr(S.create_collage), { open(collage) }, Modifier.testTag("create-collage"), icon = CreateIcons.Collage)
    model.film?.let { film -> SecondButton(tr(S.create_film), { open(film) }, Modifier.testTag("create-film"), icon = CreateIcons.Film) }
  } else {
    Text(
      tr(if (found.photos.isEmpty()) S.create_describe_nothing else S.create_describe_only_one), Modifier.testTag("create-nothing"),
      style = MaterialTheme.typography.bodyMedium,
    )
  }
}

@Composable
private fun Understood(part: DescribedPart) {
  val colors = MaterialTheme.colorScheme
  val ink = if (part.isUsed) colors.onSurface else colors.onSurfaceVariant
  Row(
    Modifier.background(colors.surfaceContainerHighest, CircleShape).padding(horizontal = 12.dp, vertical = 7.dp).semantics(mergeDescendants = true) {},
    Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
  ) {
    Icon(iconOf(part.kind), null, Modifier.size(18.dp), tint = ink)
    Text(if (part.isUsed) part.label else tr(S.create_describe_unused, "text" to part.label), color = ink, style = MaterialTheme.typography.bodyMedium)
  }
}

private fun iconOf(kind: DescribedKind): ImageVector = when (kind) {
  DescribedKind.Person -> Icons.Person
  DescribedKind.Place -> Icons.LocationOn
  DescribedKind.Time -> Icons.CalendarToday
  DescribedKind.Favorite -> Icons.Favorite
  DescribedKind.Search -> Icons.Search
}

@Composable
private fun Moments(model: CreateModel, open: (Route) -> Unit) = Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp)) {
  Heading(S.create_moments)
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val columns = (maxWidth / 170.dp).toInt().coerceIn(1, 3)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
      for (row in model.moments.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        for (moment in row) Box(Modifier.weight(1f)) {
          MomentCard(model.ports, moment, Modifier.fillMaxWidth()) { open(moment.collage) }
          model.film(moment)?.let { film -> FilmButton(moment.title, Modifier.align(Alignment.TopEnd)) { open(film) } }
        }
        repeat(columns - row.size) { Box(Modifier.weight(1f)) }
      }
    }
  }
}

@Composable
private fun MomentCard(ports: CreatePorts, moment: CreateModel.Moment, modifier: Modifier, open: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val shape = MaterialTheme.shapes.medium
  Column(
    modifier.testTag("create-moment").focusRing(source, shape).pressed(source, Press.Card).clickable(source, null, role = Role.Button, onClick = open)
      .clearAndSetSemantics {
        contentDescription = moment.title
        role = Role.Button
        onClick {
          open()
          true
        }
      },
    Arrangement.spacedBy(8.dp),
  ) {
    Row(Modifier.fillMaxWidth().aspectRatio(4f / 3).clip(shape), Arrangement.spacedBy(2.dp)) {
      for (photo in moment.photos.take(2)) CreatePicture(ports, photo, CreatePictureSize.Page, Modifier.weight(1f).fillMaxHeight())
    }
    Text(moment.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
  }
}

/** On the pictures of a moment, whose own tap makes a collage. */
@Composable
private fun FilmButton(title: String, modifier: Modifier, onClick: () -> Unit) {
  Box(modifier.size(48.dp), Alignment.Center) { Box(Modifier.size(36.dp).background(OnPhoto.scrim, CircleShape)) }
  RoundButton(CreateIcons.Film, tr(S.film_of, "title" to title), "create-moment-film", modifier, OnPhoto.content, onClick = onClick)
}

/** A photo that fills its place, which is gray until it is here. */
@Composable
internal fun CreatePicture(ports: CreatePorts, photo: CreatePhoto, size: CreatePictureSize, modifier: Modifier = Modifier) {
  val picture by produceState<Bitmap?>(null, ports, photo.id) { value = ports.pictureOrNull(photo, size) }
  FadedPicture(picture, modifier)
}

@Composable
internal fun FadedPicture(picture: Bitmap?, modifier: Modifier = Modifier) = Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
  val shown by animateFloatAsState(if (picture == null) 0f else 1f, LocalMotionPolicy.current.fade(), label = "picture")
  if (picture != null) Image(remember(picture) { picture.asImageBitmap() }, null, Modifier.fillMaxSize().alpha(shown), contentScale = ContentScale.Crop)
}
