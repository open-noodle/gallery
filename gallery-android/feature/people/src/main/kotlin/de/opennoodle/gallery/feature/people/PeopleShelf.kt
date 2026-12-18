package de.opennoodle.gallery.feature.people

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/**
 * The Library's shelf of people: everybody, spaces' people too, as their page has them. Nothing at all while there is nobody. The
 * app puts it into the Library; [PeopleModel.retry] is what a tap on that tab calls.
 */
@Composable
fun PeopleShelf(model: PeopleModel, faces: FacePictures, onOpen: (PersonRef) -> Unit, onAll: () -> Unit, modifier: Modifier = Modifier, face: Dp = 76.dp) {
  val state by model.state.collectAsStateWithLifecycle()
  PeopleShelf(state, faces, onOpen, onAll, modifier, face)
}

@Composable
fun PeopleShelf(state: PeopleState, faces: FacePictures, onOpen: (PersonRef) -> Unit, onAll: () -> Unit, modifier: Modifier = Modifier, face: Dp = 76.dp) {
  val people = state.list.people
  if (people.isEmpty()) return
  Column(modifier.fillMaxWidth().testTag("people-shelf")) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(tr(S.people), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
      QuietButton(tr(S.all), "people-all", onClick = onAll)
    }
    LazyRow(Modifier.testTag("people-row"), contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      items(people.take(SHELF), { key(it.ref) }) { Dot(it, face, faces, state.rules.isOnline, onOpen) }
    }
  }
}

/**
 * A person as the Collections page's people widget draws them (#1425): the shelf's face and name, the face as large as its place
 * allows, at most 160. The widget's arrangement counts on these numbers (`WidgetShapes.PERSON_LARGEST`).
 */
@Composable
fun PersonInPlace(person: Person, faces: FacePictures, isOnline: Boolean, onOpen: (PersonRef) -> Unit, modifier: Modifier) {
  BoxWithConstraints(modifier, Alignment.Center) {
    val side = minOf(maxWidth - 8.dp, maxHeight - 24.dp, 160.dp).coerceAtLeast(24.dp)
    Dot(person, side, faces, isOnline, onOpen)
  }
}

@Composable
private fun Dot(person: Person, size: Dp, faces: FacePictures, isOnline: Boolean, onOpen: (PersonRef) -> Unit) {
  val source = remember { MutableInteractionSource() }
  val label = nameOf(person)
  Column(
    Modifier.width(size + 8.dp).testTag("shelf-person:${person.ref.id}").clickable(source, null, role = Role.Button, onClickLabel = tr(S.view_person)) { onOpen(person.ref) }
      .semantics { contentDescription = label },
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Face(person, size, faces, Modifier.focusRing(source, CircleShape).pressed(source, Press.Card), isOnline)
    Text(
      if (person.hasName) person.name else "", Modifier.padding(top = 7.dp).clearAndSetSemantics { }, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium,
      textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
  }
}

private const val SHELF = 16
