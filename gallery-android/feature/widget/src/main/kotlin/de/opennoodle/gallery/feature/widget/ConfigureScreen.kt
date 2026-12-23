package de.opennoodle.gallery.feature.widget

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.ui.design.components.Icons
import java.text.Normalizer
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

/** One collection a photo frame can be set to: [subtitle] says which Space a person is of. */
internal class ChoiceRow(val choice: PhotoChoice, val name: String, val subtitle: String? = null) {
  val tag: String
    get() = when (choice) {
      is PhotoChoice.Album -> "album:$name"
      is PhotoChoice.Space -> "space:$name"
      is PhotoChoice.Person -> "person:$name"
      is PhotoChoice.SpacePerson -> "space-person:$name"
      else -> choice.source.identity
    }
}

internal sealed interface ConfigureState {
  data object Loading : ConfigureState

  /** The widget can be added nonetheless, and says the same. */
  data object SignedOut : ConfigureState

  /** [spaces] and [people] null: not read yet, and a choice of one stays. */
  class Ready(val albums: List<ChoiceRow>, val spaces: List<ChoiceRow>? = emptyList(), val people: List<ChoiceRow>? = emptyList()) : ConfigureState
}

/**
 * [albums] and [spaces] were synced, so this works without the server; [people] are the server's, null while they are not read,
 * those without a name left out as on the People page.
 */
internal fun configureState(signedIn: Boolean, albums: List<Album>?, spaces: List<Space>? = emptyList(), people: List<Person>? = emptyList()): ConfigureState {
  if (!signedIn) return ConfigureState.SignedOut
  if (albums == null) return ConfigureState.Loading
  val byName = compareBy<ChoiceRow, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.subtitle.orEmpty() }
  val spaceNames = spaces.orEmpty().associate { it.id to ServerText.line(it.name) }
  return ConfigureState.Ready(
    albums.map { ChoiceRow(PhotoChoice.Album(it.id), ServerText.line(it.name)) }.sortedWith(byName),
    spaces?.map { ChoiceRow(PhotoChoice.Space(it.id), ServerText.line(it.name)) }?.sortedWith(byName),
    people?.filter { it.hasName && (it.ref.space == null || it.ref.space in spaceNames) }?.map { person ->
      val space = person.ref.space
      if (space == null) ChoiceRow(PhotoChoice.Person(person.ref.id), ServerText.line(person.name))
      else ChoiceRow(PhotoChoice.SpacePerson(space, person.ref.id), ServerText.line(person.name), spaceNames[space])
    }?.sortedWith(byName),
  )
}

/** A collection that is not there any more is as if none had been chosen; one of a list not read yet stays. */
internal fun WidgetSettings.among(state: ConfigureState.Ready): WidgetSettings {
  val listed = when (choice) {
    is PhotoChoice.Album -> state.albums
    is PhotoChoice.Space -> state.spaces
    is PhotoChoice.Person, is PhotoChoice.SpacePerson -> state.people
    else -> return this
  } ?: return this
  return if (listed.none { it.choice == choice }) copy(choice = PhotoChoice.All) else this
}

/** A pulse's: one Space, or All Spaces, which is also what a Space no longer listed and anything else becomes. */
internal fun WidgetSettings.amongSpaces(state: ConfigureState.Ready): WidgetSettings = when (val chosen = choice) {
  PhotoChoice.Spaces -> this
  is PhotoChoice.Space -> if (state.spaces == null || state.spaces.any { it.choice == chosen }) this else copy(choice = PhotoChoice.Spaces)
  else -> copy(choice = PhotoChoice.Spaces)
}

/** A mosaic's: an album or a Space that is listed, or one of a list not read yet; anything else is no choice yet. */
internal fun WidgetSettings.amongCollections(state: ConfigureState.Ready): WidgetSettings? = when (val chosen = choice) {
  is PhotoChoice.Album -> takeIf { state.albums.any { it.choice == chosen } }
  is PhotoChoice.Space -> takeIf { state.spaces == null || state.spaces.any { it.choice == chosen } }
  else -> null
}

/** A person widget's: a person or a Space person that is listed, or one of a list not read yet; anything else is no choice yet. */
internal fun WidgetSettings.amongPeople(state: ConfigureState.Ready): WidgetSettings? = when (val chosen = choice) {
  is PhotoChoice.Person, is PhotoChoice.SpacePerson -> takeIf { state.people == null || state.people.any { it.choice == chosen } }
  else -> null
}

/** A Birthdays widget's: everyone's, the favorites', or a Space's that is listed or of a list not read yet; anything else is everyone's. */
internal fun WidgetSettings.amongBirthdays(state: ConfigureState.Ready): WidgetSettings {
  val chosen = choice as? PhotoChoice.Birthdays ?: return copy(choice = PhotoChoice.Birthdays(null))
  val space = (chosen.of as? WidgetSource.Birthdays.Whose.Space)?.id ?: return this
  return if (state.spaces == null || state.spaces.any { (it.choice as? PhotoChoice.Space)?.id == space }) this else copy(choice = PhotoChoice.Birthdays(null))
}

/** Whether [row] is found by [query], whatever its case and accents, by its name or its Space's. */
internal fun ChoiceRow.matches(query: String): Boolean {
  val wanted = fold(query)
  return wanted.isEmpty() || fold(name).contains(wanted) || subtitle?.let { fold(it).contains(wanted) } == true
}

private fun fold(text: String) = Normalizer.normalize(text.trim().lowercase(), Normalizer.Form.NFD).replace(MARKS, "")

private val MARKS = Regex("\\p{Mn}+")

/** [kind]: a photo frame's choices and caption, or a pulse's Spaces. */
@Composable
internal fun ConfigureScreen(
  state: ConfigureState, settings: WidgetSettings, onChange: (WidgetSettings) -> Unit, onDone: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
  kind: WidgetKind = WidgetKind.Random,
) {
  val title = when (kind) {
    WidgetKind.Pulse -> S.widget_pulse_title
    WidgetKind.Mosaic -> S.widget_mosaic_title
    WidgetKind.Person -> S.person
    WidgetKind.Birthdays -> S.widget_birthdays_title
    else -> S.widget_photo_frame_title
  }
  LargePage(tr(title), onBack, modifier.semantics { testTagsAsResourceId = true }) {
    Column(
      Modifier.padding(top = largePageTop()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      when (state) {
        ConfigureState.Loading -> {
          val loading = tr(S.loading)
          LoadingSpinner(Modifier.semantics(mergeDescendants = true) { contentDescription = loading })
        }
        ConfigureState.SignedOut -> Column(Modifier.page().weight(1f).padding(24.dp), Arrangement.spacedBy(24.dp, Alignment.CenterVertically)) {
          Text(tr(S.widget_sign_in), Modifier.fillMaxWidth().testTag("signed-out"), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
          MainButton(tr(S.done), onDone, Modifier.testTag("done"))
        }
        is ConfigureState.Ready ->
          when (kind) {
            WidgetKind.Pulse -> Spaces(state, settings.amongSpaces(state), onChange, onDone, Modifier.page().weight(1f))
            WidgetKind.Mosaic -> Collections(state, settings.amongCollections(state), onChange, onDone, Modifier.page().weight(1f))
            WidgetKind.Person -> Collections(state, settings.amongPeople(state), onChange, onDone, Modifier.page().weight(1f), people = true)
            WidgetKind.Birthdays -> Birthdays(state, settings.amongBirthdays(state), onChange, onDone, Modifier.page().weight(1f))
            else -> Ready(state, settings.among(state), onChange, onDone, Modifier.page().weight(1f))
          }
      }
    }
  }
}

private fun Modifier.page() = widthIn(max = 528.dp).fillMaxWidth()

/** All photos and favorites, then albums, Spaces and people, each a section, found by a search; then the caption. */
@Composable
private fun Ready(state: ConfigureState.Ready, settings: WidgetSettings, onChange: (WidgetSettings) -> Unit, onDone: () -> Unit, modifier: Modifier) {
  fun choose(choice: PhotoChoice) = onChange(settings.copy(choice = choice))
  var query by rememberSaveable { mutableStateOf("") }
  val library = listOf(ChoiceRow(PhotoChoice.All, tr(S.all_photos)), ChoiceRow(PhotoChoice.Favorites, tr(S.favorites)))
  val sections = listOf(
    "library" to null to library,
    "albums" to tr(S.albums) to state.albums,
    "spaces" to tr(S.spaces) to state.spaces.orEmpty(),
    "people" to tr(S.people) to state.people.orEmpty(),
  ).map { (head, rows) -> head to rows.filter { it.matches(query) } }.filter { (_, rows) -> rows.isNotEmpty() }
  LazyColumn(modifier.testTag("choices").selectableGroup()) {
    item("search") {
      OutlinedTextField(
        query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).testTag("search"), singleLine = true,
        placeholder = { Text(tr(S.search)) }, leadingIcon = { Icon(Icons.Search, null) }, shape = CircleShape,
      )
    }
    for ((head, rows) in sections) {
      val (key, title) = head
      if (title != null) item("heading-$key") { GroupHeading(title, Modifier.padding(start = 18.dp, end = 24.dp)) }
      items(rows, { "$key:${it.choice.source.identity}" }) { row ->
        Choice(row.name, row.subtitle, settings.choice == row.choice, row.tag) { choose(row.choice) }
      }
    }
    // With large type a fixed foot would leave no room for the list.
    item("caption") {
      Column {
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        GroupHeading(tr(S.widget_caption), Modifier.padding(start = 18.dp, end = 24.dp))
        Column(Modifier.selectableGroup()) {
          val caption = settings.shownCaption
          Choice(tr(S.widget_caption_off), null, caption == Caption.Off, "caption-off") { onChange(settings.withCaption(Caption.Off)) }
          Choice(tr(S.widget_caption_place_date), null, caption == Caption.Place, "caption-place") { onChange(settings.withCaption(Caption.Place)) }
          // All photos have no name to show.
          Choice(tr(S.widget_caption_collection_name), null, caption == Caption.Name, "caption-name", enabled = settings.choice != PhotoChoice.All) {
            onChange(settings.withCaption(Caption.Name))
          }
        }
      }
    }
  }
  MainButton(tr(S.save), onDone, Modifier.page().padding(horizontal = 24.dp, vertical = 12.dp).testTag("done"))
}

/**
 * Albums, then Spaces, each a section, found by a search; with [people], the viewer's own people, then each Space's under the Space's
 * name. Saved once one is chosen. [settings] null: none is yet.
 */
@Composable
private fun Collections(
  state: ConfigureState.Ready, settings: WidgetSettings?, onChange: (WidgetSettings) -> Unit, onDone: () -> Unit, modifier: Modifier, people: Boolean = false,
) {
  var query by rememberSaveable { mutableStateOf("") }
  val listed = if (!people) {
    listOf("albums" to tr(S.albums) to state.albums, "spaces" to tr(S.spaces) to state.spaces.orEmpty())
  } else {
    // A Space's people under its name, as the People page groups them.
    val (own, ofSpaces) = state.people.orEmpty().partition { it.choice is PhotoChoice.Person }
    listOf("people" to tr(S.people) to own) +
      ofSpaces.groupBy { (it.choice as PhotoChoice.SpacePerson).space }.map { (space, rows) -> "space-$space" to rows.first().subtitle.orEmpty() to rows }
      .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.first.second })
  }
  val sections = listed
    .map { (head, rows) -> head to rows.filter { it.matches(query) } }.filter { (_, rows) -> rows.isNotEmpty() }
  LazyColumn(modifier.testTag("choices").selectableGroup()) {
    item("search") {
      OutlinedTextField(
        query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).testTag("search"), singleLine = true,
        placeholder = { Text(tr(S.search)) }, leadingIcon = { Icon(Icons.Search, null) }, shape = CircleShape,
      )
    }
    for ((head, rows) in sections) {
      val (key, title) = head
      item("heading-$key") { GroupHeading(title, Modifier.padding(start = 18.dp, end = 24.dp)) }
      items(rows, { "$key:${it.choice.source.identity}" }) { row ->
        Choice(row.name, null, settings?.choice == row.choice, row.tag) { onChange((settings ?: WidgetSettings()).copy(choice = row.choice)) }
      }
    }
  }
  MainButton(tr(S.save), onDone, Modifier.page().padding(horizontal = 24.dp, vertical = 12.dp).testTag("done"), enabled = settings != null)
}

/** All Spaces, then each, found by a search. */
@Composable
private fun Spaces(state: ConfigureState.Ready, settings: WidgetSettings, onChange: (WidgetSettings) -> Unit, onDone: () -> Unit, modifier: Modifier) {
  var query by rememberSaveable { mutableStateOf("") }
  val rows = state.spaces.orEmpty().filter { it.matches(query) }
  LazyColumn(modifier.testTag("choices").selectableGroup()) {
    item("search") {
      OutlinedTextField(
        query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).testTag("search"), singleLine = true,
        placeholder = { Text(tr(S.search)) }, leadingIcon = { Icon(Icons.Search, null) }, shape = CircleShape,
      )
    }
    item("all") { Choice(tr(S.widget_all_spaces), null, settings.choice == PhotoChoice.Spaces, "spaces") { onChange(settings.copy(choice = PhotoChoice.Spaces)) } }
    if (rows.isNotEmpty()) item("heading") { GroupHeading(tr(S.spaces), Modifier.padding(start = 18.dp, end = 24.dp)) }
    items(rows, { it.choice.source.identity }) { row -> Choice(row.name, null, settings.choice == row.choice, row.tag) { onChange(settings.copy(choice = row.choice)) } }
  }
  MainButton(tr(S.save), onDone, Modifier.page().padding(horizontal = 24.dp, vertical = 12.dp).testTag("done"))
}

/** Everyone's, the favorites', then each Space's, found by a search. */
@Composable
private fun Birthdays(state: ConfigureState.Ready, settings: WidgetSettings, onChange: (WidgetSettings) -> Unit, onDone: () -> Unit, modifier: Modifier) {
  var query by rememberSaveable { mutableStateOf("") }
  val rows = state.spaces.orEmpty().filter { it.matches(query) }
  fun choose(choice: PhotoChoice) = onChange(settings.copy(choice = choice))
  LazyColumn(modifier.testTag("choices").selectableGroup()) {
    item("search") {
      OutlinedTextField(
        query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).testTag("search"), singleLine = true,
        placeholder = { Text(tr(S.search)) }, leadingIcon = { Icon(Icons.Search, null) }, shape = CircleShape,
      )
    }
    for (whose in listOf(null, WidgetSource.Birthdays.Whose.Favorites)) {
      val choice = PhotoChoice.Birthdays(whose)
      item(choice.source.identity) {
        Choice(tr(if (whose == null) S.widget_birthdays_everyone else S.favorites), null, settings.choice == choice, choice.source.identity) { choose(choice) }
      }
    }
    if (rows.isNotEmpty()) item("heading") { GroupHeading(tr(S.spaces), Modifier.padding(start = 18.dp, end = 24.dp)) }
    items(rows, { it.choice.source.identity }) { row ->
      val choice = PhotoChoice.Birthdays(WidgetSource.Birthdays.Whose.Space((row.choice as PhotoChoice.Space).id))
      Choice(row.name, null, settings.choice == choice, row.tag) { choose(choice) }
    }
  }
  MainButton(tr(S.save), onDone, Modifier.page().padding(horizontal = 24.dp, vertical = 12.dp).testTag("done"))
}

@Composable
private fun Choice(title: String, subtitle: String?, selected: Boolean, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
  val haptics = LocalHaptics.current
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected, enabled, Role.RadioButton) {
      haptics.play(Haptic.Tick)
      onClick()
    }.testTag(tag).padding(horizontal = 24.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    RadioButton(selected, null, enabled = enabled)
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}
