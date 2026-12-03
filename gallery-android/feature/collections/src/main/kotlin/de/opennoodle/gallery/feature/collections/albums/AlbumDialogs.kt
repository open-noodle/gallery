package de.opennoodle.gallery.feature.collections.albums

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

/**
 * A name and a description, as a new album or a space has them, or an existing one is changed. [onSave] is done when it returns; a
 * failure it returns is said in the dialog, which stays.
 */
@Composable
fun NameDialog(
  title: String,
  confirm: String,
  name: String = "",
  description: String = "",
  nameLabel: String = tr(S.album_name),
  descriptionLabel: String = tr(S.description),
  onSave: suspend (name: String, description: String) -> String?,
  onDismiss: () -> Unit,
  more: (@Composable ColumnScope.() -> Unit)? = null,
) {
  var text by rememberSaveable { mutableStateOf(name) }
  var about by rememberSaveable { mutableStateOf(description) }
  var busy by remember { mutableStateOf(false) }
  var problem by remember { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  val focus = remember { FocusRequester() }
  var wasAsked by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    if (!wasAsked) runCatching { focus.requestFocus() }
    wasAsked = true
  }
  val isBlank = text.isBlank()
  fun save() {
    if (isBlank || busy) return
    busy = true
    problem = null
    scope.launch {
      problem = onSave(text.trim(), about.trim())
      busy = false
    }
  }
  AlertDialog(
    onDismissRequest = { if (!busy) onDismiss() },
    modifier = Modifier.semantics { testTagsAsResourceId = true },
    title = { Text(title) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
          text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus).testTag("name"), singleLine = true, label = { Text(nameLabel) },
          isError = isBlank && text != name, supportingText = if (isBlank && text != name) ({ Text(tr(S.name_required)) }) else null,
          keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        )
        OutlinedTextField(
          about, { about = it }, Modifier.fillMaxWidth().testTag("description"), label = { Text(descriptionLabel) }, minLines = 2, maxLines = 5,
          keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
        )
        more?.invoke(this)
        problem?.let { Problem(it) }
      }
    },
    confirmButton = { TextButton(::save, Modifier.testTag("confirm"), enabled = !isBlank && !busy) { Text(confirm) } },
    dismissButton = { TextButton(onDismiss, Modifier.testTag("other"), enabled = !busy) { Text(tr(S.cancel)) } },
  )
}

@Composable
fun CreateAlbumDialog(onCreate: suspend (name: String, description: String) -> Unit, onDismiss: () -> Unit) =
  NameDialog(tr(S.create_album), tr(S.create), onSave = { name, description -> onCreate(name, description); null }, onDismiss = onDismiss)
