package de.opennoodle.gallery.feature.viewer

import android.content.ClipData
import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Age
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PhotoExif
import de.opennoodle.gallery.core.api.PhotoInfo
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.api.ageAt
import de.opennoodle.gallery.core.api.facts
import de.opennoodle.gallery.core.api.takenAt
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * The details of [photo] (slice 23): when and where, what with, who is on it, what the user wrote, rated and tagged, where else it is.
 * What was synced shows offline; what needs the server says so. Only the owner changes anything (appendix B).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotoDetails(photo: AssetDetails, source: DetailsSource) {
  val context by source.context.collectAsStateWithLifecycle()
  val asset = photo.ref.remote
  val info by remember(source, asset) { asset?.let(source::info) ?: flowOf(null) }.collectAsStateWithLifecycle(null)
  val people by produceState(emptyList<Person>(), source, asset, photo.owner, context.isOnline) {
    if (asset != null) value = source.people(asset, photo.owner)
  }
  var tagsChanged by remember(asset) { mutableStateOf(0) }
  val tagsOn = context.preferences?.tags == true
  val tags by produceState<PhotoTags?>(null, source, asset, context.isOnline, tagsOn, tagsChanged) {
    if (asset != null && tagsOn) value = source.tags(asset)
  }
  val edits = detailEdits(photo.facts(), context)
  val sections = sheetSections(photo, info, people.size, tags, context)
  val here = remember { ZoneId.systemDefault() }
  val taken = takenAt(info?.exif, photo.createdAt, here)
  val scope = rememberCoroutineScope()
  var problem by remember(asset) { mutableStateOf<String?>(null) }
  val failed = tr(S.details_change_failed)
  fun change(mutation: Mutation, after: (Boolean) -> Unit = {}) {
    problem = null
    // Begun here, so that it goes on when the sheet does not.
    val started = source.change(mutation)
    scope.launch {
      val result = started.await()
      if (!result.isSuccess) problem = failed
      after(result.isSuccess)
    }
  }
  var editing by rememberSaveable(asset) { mutableStateOf<String?>(null) }

  Column(Modifier.fillMaxWidth().testTag("photo-details")) {
    problem?.let { text ->
      Text(
        text, Modifier.padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("details-problem"),
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
      )
    }
    for (section in sections) when (section) {
      Section.Date -> DateSection(taken, edits[DetailEdit.DateTime]) { editing = EDIT_DATE }
      Section.Offline -> OfflineNote(tr(S.details_offline))
      Section.Owner -> Text(
        tr(S.shared_by_user, "user" to info?.ownerName.orEmpty()), Modifier.padding(top = 10.dp).testTag("details-owner"),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
      )
      Section.Description -> Description(info?.exif?.description.orEmpty(), edits[DetailEdit.Description], asset) { text, done ->
        change(Mutation.SetDescription(asset!!, text)) { ok -> done(ok) }
      }
      Section.People -> PeopleStrip(people, taken, source)
      Section.Location -> Location(info?.exif, edits[DetailEdit.Location], source) { editing = EDIT_PLACE }
      Section.Technical -> Technical(photo, info?.exif)
      Section.Rating -> Rating(info?.exif?.rating, edits[DetailEdit.Rating]) { change(Mutation.SetRating(asset!!, it)) }
      Section.Tags -> Tags(tags, edits[DetailEdit.Tags], onRemove = { tag ->
        change(Mutation.RemoveTag(listOf(asset!!), tag.id)) { if (it) tagsChanged++ }
      }) { editing = EDIT_TAGS }
      Section.AppearsIn -> AppearsIn(info!!, source)
      Section.Troubleshoot -> Row(
        Modifier.fillMaxWidth().padding(top = 18.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
          .heightIn(min = 56.dp).clickable(role = Role.Button) { source.open(Route.Troubleshoot(photo.ref.row)) }.padding(horizontal = 18.dp)
          .testTag("details-troubleshoot"),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Wrench, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(tr(S.troubleshoot), Modifier.padding(start = 16.dp), fontWeight = FontWeight.Medium)
      }
    }
  }

  when (editing) {
    EDIT_DATE -> {
      val (start, zone) = remember(asset) { pickerStart(taken, info?.exif?.timeZone, here) }
      DateTimeDialog(start, zone.id, onSave = { at ->
        editing = null
        change(Mutation.SetDateTime(listOfNotNull(asset), at))
      }) { editing = null }
    }
    EDIT_PLACE -> asset?.let { source.EditLocation(it) { result -> if (result != null && !result.isSuccess) problem = failed; editing = null } }
    EDIT_TAGS -> TagPicker(source::allTags, (tags as? PhotoTags.Known)?.tags.orEmpty().map { it.id }.toSet(), onSave = { picked, made ->
      editing = null
      change(Mutation.AddTags(listOfNotNull(asset), picked, made)) { if (it) tagsChanged++ }
    }) { editing = null }
  }
}

private const val EDIT_DATE = "date"
private const val EDIT_PLACE = "place"
private const val EDIT_TAGS = "tags"

/** A value that a long press copies (`sheet_tile.widget.dart`); TalkBack offers it as the long press action. */
@Composable
private fun Modifier.copies(text: String): Modifier {
  val clipboard = LocalClipboard.current
  val haptics = LocalHaptics.current
  val scope = rememberCoroutineScope()
  val label = tr(S.copy_to_clipboard)
  val copy = {
    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(text, text))) }
    haptics.play(Haptic.LongPress)
  }
  return pointerInput(text) { detectTapGestures(onLongPress = { copy() }) }.semantics {
    onLongClick(label) {
      copy()
      true
    }
  }
}

@Composable
private fun DateSection(taken: ZonedDateTime, edit: EditState?, onEdit: () -> Unit) {
  val locale = LocalStrings.current.locale.locale
  val is24 = DateFormat.is24HourFormat(LocalContext.current)
  val day = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "yMMMMEEEEd"), locale).format(taken)
  val time = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, if (is24) "Hm" else "hma"), locale).format(taken)
  val line = "$time$SEPARATOR${gmt(taken.offset)}"
  Row(verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).copies("$day, $line").testTag("details-date")) {
      Text(day, Modifier.semantics { heading() }, fontSize = 24.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold)
      Text(line, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
    }
    if (edit != null) IconButton(onEdit, Modifier.testTag("details-edit-date"), enabled = edit == EditState.Allowed) {
      Icon(ViewerIcons.Edit, tr(S.edit_date_and_time))
    }
  }
}

@Composable
private fun OfflineNote(text: String) {
  Row(
    Modifier.padding(top = 10.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag("details-offline"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(ViewerIcons.CloudOff, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(text, Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
  }
}

/** Written where it is shown; saved when the field is left or done (`description.widget.dart`). A failure puts back what was there. */
@Composable
private fun Description(synced: String, edit: EditState?, key: Any?, save: (String, (Boolean) -> Unit) -> Unit) {
  var draft by rememberSaveable(key) { mutableStateOf<String?>(null) }
  var focused by remember { mutableStateOf(false) }
  // Done and then leaving the field send it once.
  var sent by remember(key) { mutableStateOf<String?>(null) }
  val focus = LocalFocusManager.current
  val text = draft ?: synced
  fun leave() {
    val wrote = draft?.trim() ?: return
    if (wrote == synced.trim()) {
      draft = null
      return
    }
    if (wrote == sent) return
    sent = wrote
    draft = wrote
    // Kept until the change shows; a failure puts back what was there.
    save(wrote) { ok ->
      if (!ok) {
        draft = null
        sent = null
      }
    }
  }
  LaunchedEffect(synced) { if (!focused && draft?.trim() == synced.trim()) draft = null }
  if (edit == null) {
    Text(
      synced, Modifier.padding(top = 12.dp).fillMaxWidth().copies(synced).testTag("details-description"),
      style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
    )
    return
  }
  val colors = MaterialTheme.colorScheme
  val enabled = edit == EditState.Allowed
  val hint = tr(S.add_a_description)
  BasicTextField(
    text, { draft = it },
    Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 48.dp).testTag("details-description").semantics { if (text.isEmpty()) contentDescription = hint }
      .onFocusChanged {
        if (focused && !it.isFocused) leave()
        focused = it.isFocused
      },
    enabled = enabled,
    textStyle = MaterialTheme.typography.bodyLarge.copy(color = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = .6f), textDirection = TextDirection.Content),
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    // Leaving the field saves it.
    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
    cursorBrush = SolidColor(colors.primary),
    decorationBox = { field ->
      Box(Modifier.padding(vertical = 4.dp)) {
        if (text.isEmpty()) Text(hint, color = colors.onSurfaceVariant.copy(alpha = if (enabled) 1f else .5f), style = MaterialTheme.typography.bodyLarge)
        field()
      }
    },
  )
}

@Composable
private fun SectionTitle(text: String) {
  Text(
    text, Modifier.padding(top = 22.dp, bottom = 10.dp).semantics { heading() },
    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
  )
}

/** Who is on it, with their age then where a birthday is known; a tap opens their page (`people_details.widget.dart`). */
@Composable
private fun PeopleStrip(people: List<Person>, taken: ZonedDateTime, source: DetailsSource) {
  SectionTitle(tr(S.people))
  LazyRow(Modifier.testTag("details-people"), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    items(people, key = { "${it.ref.id}:${it.ref.space}" }) { person ->
      val face by produceState<ImageBitmap?>(null, person) { value = source.face(person) }
      val route = Route.Person(person.ref.id, person.ref.space)
      val age = person.birthDate?.let { ageAt(it, taken.toLocalDate()) }?.let { ageText(it) }
      val name = person.name.ifBlank { tr(S.add_a_name) }
      Column(
        Modifier.widthIn(min = 76.dp, max = 128.dp).clip(RoundedCornerShape(16.dp)).clickable(enabled = source.canOpen(route), role = Role.Button) { source.open(route) }
          .padding(vertical = 4.dp).semantics(mergeDescendants = true) { contentDescription = listOfNotNull(person.name.ifBlank { null }, age).joinToString(", ").ifEmpty { name } },
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Box(Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
          face?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        Text(
          name, Modifier.padding(top = 5.dp), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
          color = if (person.hasName) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
        )
        age?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, textAlign = TextAlign.Center) }
      }
    }
  }
}

@Composable
private fun ageText(age: Age): String = when (age) {
  is Age.Months -> tr(S.person_age_months, "months" to age.months)
  is Age.YearAndMonths -> tr(S.person_age_year_months, "months" to age.months)
  is Age.Years -> tr(S.person_age_years, "years" to age.years)
}

/** A small map that a tap opens in another app (`exif_map.dart`), the place's name, and the way into the app's own map. */
@Composable
private fun Location(exif: PhotoExif?, edit: EditState?, source: DetailsSource, onEdit: () -> Unit) {
  val at = exif?.at
  Spacer(Modifier.height(18.dp))
  if (at == null) {
    // Only the owner gets here without a place.
    Row(
      Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).heightIn(min = 56.dp)
        .clickable(enabled = edit == EditState.Allowed, role = Role.Button, onClick = onEdit).padding(horizontal = 18.dp).alpha(if (edit == EditState.Allowed) 1f else .5f)
        .testTag("details-add-location"),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(ViewerIcons.Place, null, tint = MaterialTheme.colorScheme.primary)
      Text(tr(S.add_a_location), Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
    }
    return
  }
  Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).testTag("details-location")) {
    source.MapPicture(at, { source.viewPlace(at) }, Modifier.fillMaxWidth())
    Row(Modifier.padding(start = 18.dp, end = 6.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f).copies(coordinates(at))) {
        placeName(exif)?.let { Text(it, fontWeight = FontWeight.SemiBold) }
        Text(coordinates(at), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr))
      }
      if (edit != null) IconButton(onEdit, Modifier.testTag("details-edit-location"), enabled = edit == EditState.Allowed) {
        Icon(ViewerIcons.Edit, tr(S.edit_location))
      }
    }
    val map = Route.Map(at)
    if (source.canOpen(map)) TextButton({ source.open(map) }, Modifier.padding(start = 6.dp, bottom = 4.dp).testTag("details-view-in-map")) {
      Icon(ViewerIcons.Map, null, Modifier.size(18.dp))
      Text(tr(S.view_in_map), Modifier.padding(start = 8.dp))
    }
  }
}

/** The file, the camera and the lens (`technical_details.widget.dart`). */
@Composable
private fun Technical(photo: AssetDetails, exif: PhotoExif?) {
  SectionTitle(tr(S.details))
  val w = photo.shownWidth()
  val h = photo.shownHeight()
  val file = listOfNotNull(exif?.fileSize?.let(::bytes), if (w != null && h != null) "$w × $h" else null).joinToString(SEPARATOR)
  Fact(if (photo.kind == AssetKind.Video) ViewerIcons.Video else ViewerIcons.Image, photo.name, file.ifEmpty { null }, "details-file")
  cameraName(exif?.make, exif?.model)?.let { Fact(Icons.Camera, it, exif?.let(::exposure), "details-camera") }
  val lens = exif?.lens
  val facts = exif?.let(::lensFacts)
  if (lens != null) Fact(ViewerIcons.Lens, lens, facts, "details-lens") else if (facts != null) Fact(ViewerIcons.Lens, facts, null, "details-lens")
}

@Composable
private fun Fact(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String?, tag: String) {
  Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).copies(title).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.padding(start = 16.dp)) {
      Text(title, fontWeight = FontWeight.Medium)
      sub?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.ContentOrLtr)) }
    }
  }
}

/** Five stars; the one that is chosen again clears it (the prototype; the Flutter app has a clear button). */
@Composable
private fun Rating(rating: Int?, edit: EditState?, onRate: (Int?) -> Unit) {
  val haptics = LocalHaptics.current
  val stars = (rating ?: 0).coerceIn(0, 5)
  SectionTitle(tr(S.rating))
  Row(Modifier.testTag("details-rating"), verticalAlignment = Alignment.CenterVertically) {
    for (k in 1..5) {
      val label = tr(S.rating_count, "count" to k)
      IconButton(
        {
          val next = if (stars == k) null else k
          haptics.play(if (next == null) Haptic.ToggleOff else Haptic.ToggleOn)
          onRate(next)
        },
        Modifier.testTag("details-star-$k").semantics { selected = k == stars },
        enabled = edit == EditState.Allowed,
      ) {
        Icon(if (k <= stars) ViewerIcons.Star else ViewerIcons.StarBorder, label, tint = if (k <= stars) STAR else MaterialTheme.colorScheme.outline)
      }
    }
  }
}

private val STAR = Color(0xFFF2B53A)

/** The owner's tags, to take off and add to; others' only to read (#796). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Tags(tags: PhotoTags?, edit: EditState?, onRemove: (Tag) -> Unit, onAdd: () -> Unit) {
  SectionTitle(tr(S.tags))
  when (tags) {
    null -> Unit
    is PhotoTags.Failed -> Text(tr(S.details_tags_offline), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    is PhotoTags.Known -> FlowRow(Modifier.testTag("details-tags"), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
      for (tag in tags.tags) Row(
        Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer).heightIn(min = 40.dp).padding(start = 14.dp, end = if (edit != null) 2.dp else 14.dp)
          .copies(tag.value).testTag("tag-${tag.value}"),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(tag.value, color = MaterialTheme.colorScheme.onSecondaryContainer, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (edit != null) IconButton({ onRemove(tag) }, Modifier.size(40.dp).testTag("untag-${tag.value}"), enabled = edit == EditState.Allowed) {
          Icon(Icons.Close, tr(S.remove_tag), Modifier.size(16.dp))
        }
      }
      if (edit != null) TextButton(onAdd, Modifier.heightIn(min = 40.dp).testTag("details-add-tag"), enabled = edit == EditState.Allowed) {
        Icon(ViewerIcons.Tag, null, Modifier.size(18.dp))
        Text(tr(S.add_tag), Modifier.padding(start = 8.dp))
      }
    }
  }
}

/** Its spaces, then its albums, each by name (`appears_in_details.widget.dart`, with spaces). */
@Composable
private fun AppearsIn(info: PhotoInfo, source: DetailsSource) {
  SectionTitle(tr(S.appears_in))
  Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).testTag("details-appears-in")) {
    for (space in info.spaces) Where(space.name, tr(S.details_space), space.cover, Route.Space(space.id), source)
    for (album in info.albums) Where(album.name, tr(S.album), album.cover, Route.Album(album.id), source)
  }
}

@Composable
private fun Where(name: String, kind: String, cover: AssetDetails?, route: Route, source: DetailsSource) {
  val picture by produceState<ImageBitmap?>(null, cover?.ref, cover?.contentVersion) { value = cover?.let { source.cover(it) } }
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = source.canOpen(route), role = Role.Button) { source.open(route) }.padding(10.dp)
      .semantics(mergeDescendants = true) {},
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
      picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
    Column(Modifier.padding(start = 14.dp)) {
      Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(kind, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    }
  }
}
