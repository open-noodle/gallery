package de.opennoodle.gallery.feature.people

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Age
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonFaces
import de.opennoodle.gallery.core.api.PersonOperation
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.ageAt
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.dockedListRoom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.shell.LocalTitleSlot
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Somebody: who they are and their photos. */
@Composable
fun PersonPage(model: PersonModel, faces: FacePictures, grid: PersonGrid, onBack: () -> Unit, modifier: Modifier = Modifier, onSearch: ((Person) -> Unit)? = null, videos: PersonVideos? = null) {
  val state by model.state.collectAsStateWithLifecycle()
  PersonScreen(
    state, faces, grid,
    remember(model, onBack) {
      object : PersonActions {
        override suspend fun name(person: PersonRef, name: String) = model.edits.name(person, name)
        override suspend fun birthday(person: PersonRef, day: LocalDate) = model.edits.birthday(person, day)
        override suspend fun faces(person: PersonRef, page: Int) = model.edits.faces(person, page)
        override suspend fun picture(person: PersonRef, face: RemoteId) = model.edits.picture(person, face, faces)
        override suspend fun details(rows: List<RowKey>) = model.photoDetails(rows)
        override fun retry() = model.retry()
        override fun back() = onBack()
        override fun search(person: Person) {
          onSearch?.invoke(person)
        }
        override val canSearch get() = onSearch != null
      }
    },
    modifier,
    videos = videos,
  )
}

interface PersonActions {
  /** Null when it was done. */
  suspend fun name(person: PersonRef, name: String): AppError?
  suspend fun birthday(person: PersonRef, day: LocalDate): AppError?

  /** Their faces, a page at a time from 1, and one of them made their picture. */
  suspend fun faces(person: PersonRef, page: Int): PersonFaces = PersonFaces(error = AppError.Unsupported)
  suspend fun picture(person: PersonRef, face: RemoteId): AppError? = AppError.Unsupported
  suspend fun details(rows: List<RowKey>): List<AssetDetails>
  fun retry()
  fun back()

  /** Search among this person's photos, where [canSearch]. */
  fun search(person: Person) = Unit
  val canSearch: Boolean get() = false
}

private enum class Open { Nothing, Options, Name, Birthday, Picture }

@Composable
fun PersonScreen(
  state: PersonState,
  faces: FacePictures,
  grid: PersonGrid,
  actions: PersonActions,
  modifier: Modifier = Modifier,
  today: LocalDate = LocalDate.now(),
  videos: PersonVideos? = null,
) {
  var open by rememberSaveable { mutableStateOf(Open.Nothing) }
  var isHeaderGone by rememberSaveable { mutableStateOf(false) }
  val person = state.person
  val access = state.access(PersonOperation.EditName)
  val dock = dockedListRoom(isSearched = false)
  // The header says the name while it is there; the title once it has gone.
  LargePage(
    if (person != null && isHeaderGone) nameOf(person) else "", actions::back, modifier,
    actions = {
      if (!state.rules.isOnline || isAway(state.details.error)) OfflineMark()
      if (person != null && actions.canSearch && state.rules.isOnline) RoundButton(Icons.Search, tr(S.search), "person-search") { actions.search(person) }
      if (person != null && access != CollectionAccess.Hidden) RoundButton(PeopleIcons.More, tr(S.show_person_options), "person-more") { open = Open.Options }
    },
  ) {
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
      Content(state, faces, grid, actions, today, videos, dock, { isHeaderGone = it }) { open = it }
    }
  }
  // Nothing stays open for somebody who may not any more.
  if (person != null) when (if (access == CollectionAccess.Hidden) Open.Nothing else open) {
    Open.Nothing -> Unit
    Open.Options -> OptionsSheet(
      nameOf(person), person.birthDate != null, access == CollectionAccess.Allowed, { open = Open.Name }, { open = Open.Birthday }, { open = Open.Nothing },
      onPicture = if (state.access(PersonOperation.EditPicture) == CollectionAccess.Hidden) null else ({ open = Open.Picture }),
    )
    Open.Name -> NameDialog(person.name, { actions.name(person.ref, it) }) { open = Open.Nothing }
    Open.Birthday -> BirthdayDialog(person.birthDate, { actions.birthday(person.ref, it) }, { open = Open.Nothing }, today)
    Open.Picture -> PictureSheet(person.ref, faces, actions) { open = Open.Nothing }
  }
}

@Composable
private fun Content(
  state: PersonState, faces: FacePictures, grid: PersonGrid, actions: PersonActions, today: LocalDate, videos: PersonVideos?, dock: Dp,
  onHeader: (Boolean) -> Unit, onOpen: (Open) -> Unit,
) {
  val person = state.person
  if (person == null) {
    val error = state.details.error
    when {
      error == null -> LoadingPerson()
      error == AppError.Gone || error == AppError.Forbidden || error == AppError.Unsupported ->
        Note(Icons.Person, tr(S.person_unavailable_title), Modifier.padding(top = largePageTop()), text = tr(S.person_unavailable_description), tag = "person-gone")
      else -> Note(
        Icons.Person, tr(S.spaces_error_loading_people), Modifier.padding(top = largePageTop()), text = tr(S.people_need_server), tag = "person-missing", onRetry = actions::retry,
      )
    }
    return
  }
  // While the page is searched its title holds the search's count, and the results start under the bar, as an album's do.
  val isSearched = LocalTitleSlot.current != null
  val header: @Composable () -> Unit = {
    Column {
      Spacer(Modifier.height(largePageTop()))
      if (isSearched) return@Column
      Header(person, state, faces, today, onOpen)
      val photos = state.photos
      if (videos != null && photos is PhotosState.Photos) VideosShelf(person.ref, photos, videos, actions::details)
    }
  }
  val photos = state.photos
  if (photos is PhotosState.Photos) {
    val shown = remember(photos.snapshot, photos.list, photos.source, actions) { PersonGridPhotos(photos.snapshot, photos.list, actions::details, photos.scope, photos.source) }
    val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues().calculateBottomPadding()
    grid.Photos(shown, header, bottom + if (dock > 0.dp) dock else 24.dp, onHeader, Modifier)
  } else Column {
    LaunchedEffect(Unit) { onHeader(false) }
    header()
    when (photos) {
      is PhotosState.Photos, PhotosState.Loading -> Unit
      PhotosState.Empty -> Note(Icons.PhotosOutline, tr(S.spaces_no_person_assets), tag = "photos-empty")
      is PhotosState.Missing -> Note(
        Icons.PhotosOutline, tr(S.person_photos_missing), text = if (isAway(photos.error)) tr(S.people_need_server) else null, tag = "photos-missing", onRetry = actions::retry,
      )
    }
  }
}

@Composable
private fun Header(person: Person, state: PersonState, faces: FacePictures, today: LocalDate, onOpen: (Open) -> Unit) {
  val name = state.access(PersonOperation.EditName)
  val birthday = state.access(PersonOperation.EditBirthday)
  val colors = MaterialTheme.colorScheme
  Row(
    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp).testTag("person-header"),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Face(person, 96.dp, faces, isOnline = state.rules.isOnline)
    Column(Modifier.weight(1f)) {
      if (person.hasName || name != CollectionAccess.Hidden) {
        val label = if (person.hasName) tr(S.edit_name) else null
        Text(
          if (person.hasName) person.name else tr(S.add_a_name),
          Modifier.semantics { heading() }.touch("header-name", name == CollectionAccess.Allowed, label) { onOpen(Open.Name) },
          color = if (person.hasName) colors.onSurface else if (name == CollectionAccess.Allowed) colors.primary else colors.onSurfaceVariant,
          style = MaterialTheme.typography.headlineMedium, maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
      }
      (state.photos as? PhotosState.Photos)?.let {
        Text(tr(S.items_count, "count" to it.snapshot.size), Modifier.padding(horizontal = 8.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
      }
      val day = person.birthDate
      if (day != null || birthday != CollectionAccess.Hidden) Row(
        Modifier.touch("header-birthday", birthday == CollectionAccess.Allowed, if (day == null) null else tr(S.edit_birthday)) { onOpen(Open.Birthday) },
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
      ) {
        val ink = if (day == null && birthday == CollectionAccess.Allowed) colors.primary else colors.onSurfaceVariant
        Icon(PeopleIcons.Cake, null, Modifier.size(16.dp), tint = ink)
        Text(if (day == null) tr(S.add_birthday) else birthdayText(day, today), color = ink, style = MaterialTheme.typography.labelLarge)
      }
    }
  }
}

@Composable
private fun Modifier.touch(tag: String, isEnabled: Boolean, label: String?, onClick: () -> Unit) =
  // As high either way: nothing moves when the server goes or comes back.
  testTag(tag).clip(MaterialTheme.shapes.small).then(if (isEnabled) Modifier.clickable(role = Role.Button, onClickLabel = label, onClick = onClick) else Modifier)
    .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 6.dp)

/** The day, and how old they are, unless they are not born yet. */
@Composable
private fun birthdayText(day: LocalDate, today: LocalDate): String {
  val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(LocalStrings.current.locale.locale).format(day)
  val age = when (val age = ageAt(day, today)) {
    null -> return date
    is Age.Months -> tr(S.person_age_months, "months" to age.months)
    is Age.YearAndMonths -> tr(S.person_age_year_months, "months" to age.months)
    is Age.Years -> tr(S.person_age_years, "years" to age.years)
  }
  return "$date ($age)"
}

@Composable
private fun LoadingPerson() {
  Row(Modifier.padding(start = 16.dp, top = largePageTop() + 8.dp).testTag("person-loading").clearAndSetSemantics { }) {
    Surface(Modifier.size(96.dp), CircleShape, MaterialTheme.colorScheme.surfaceContainerHigh) { Box(Modifier) }
  }
}
