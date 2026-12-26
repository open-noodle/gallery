package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationOften
import de.opennoodle.gallery.core.model.create.CreationRule
import de.opennoodle.gallery.core.model.create.CreationWhen
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.ChoiceSheet
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.DangerButton
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.launch

/** The rules: the user's own, and those everybody has. One that is written, and whom it is about, are steps of this page. */
@Composable
fun RulesPage(ports: CreationPorts, onBack: () -> Unit) {
  val model = remember(ports) { RulesModel(ports) }
  val people = remember(ports) { RulePeople(ports) }
  var editor by rememberSaveable(ports, stateSaver = remember(ports) { RuleEditor.saver(ports) }) { mutableStateOf<RuleEditor?>(null) }
  var picksPerson by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(model) { model.load() }
  val now = editor
  if (now == null) return Rules(model, { editor = RuleEditor(ports, it) }, onBack)
  val step = if (picksPerson) ({ picksPerson = false }) else ({ editor = null })
  OnBack(BackLayer.Selection, leave = step)
  if (picksPerson) {
    PersonPage(ports, people, step) { person ->
      now.choose(person.ref.id, person.name)
      picksPerson = false
    }
  } else {
    RulePage(now, model, people, { picksPerson = true }, step) { if (editor === now) editor = null }
  }
}

@Composable
private fun Rules(model: RulesModel, edit: (CreationRule?) -> Unit, onBack: () -> Unit) = FormPage(Modifier.testTag("creation-rules-page"), tr(S.creation_rules), onBack) {
  val ports = model.ports
  val hasMemories by ports.hasMemories.collectAsStateWithLifecycle(true)
  fun turn(rule: CreationRule, isOn: Boolean) {
    ports.scope.launch { model.turn(rule, isOn) }
  }
  Text(tr(S.creation_rules_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
  if (!hasMemories) Notice(tr(S.creation_rules_off), Modifier.testTag("creation-rules-off"))
  model.problem?.let { Problem(tr(it), Modifier.testTag("creation-rules-problem")) }
  SecondButton(tr(S.creation_rule_new), { edit(null) }, Modifier.testTag("creation-rule-new"), enabled = model.rules != null, icon = Icons.Add, fill = false)
  if (model.rules == null && model.problem == null) LoadingSpinner(Modifier.padding(top = 60.dp))
  if (model.own.isNotEmpty()) Section(S.creation_rules_own) {
    for (rule in model.own) OwnRule(rule, { turn(rule, it) }) { edit(rule) }
  }
  if (model.fixed.isNotEmpty()) Section(S.creation_rules_fixed) {
    val words = LocalStrings.current
    for (rule in model.fixed) SwitchRow(null, words.nameOf(rule), words.lineOf(rule), rule.isOn, "creation-rule:${rule.id}") { turn(rule, it) }
  }
}

@Composable
private fun Section(title: StringKey, content: @Composable () -> Unit) = Column {
  GroupHeading(tr(title))
  Group { content() }
}

/** The row opens it; the switch is a thing of its own. */
@Composable
private fun OwnRule(rule: CreationRule, turn: (Boolean) -> Unit, edit: () -> Unit) {
  val words = LocalStrings.current
  val haptics = LocalHaptics.current
  val name = words.nameOf(rule)
  ActionRow(
    null, name, "creation-rule:${rule.id}", sub = words.lineOf(rule),
    trailing = {
      Switch(
        rule.isOn,
        {
          haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
          turn(it)
        },
        Modifier.testTag("creation-rule-switch:${rule.id}").semantics { contentDescription = name },
      )
    },
    onClick = edit,
  )
}

private enum class Part { When, Make, Look, Often }

/** One rule while it is written. What it would make now is shown as it changes. */
@Composable
private fun RulePage(editor: RuleEditor, model: RulesModel, people: RulePeople, pickPerson: () -> Unit, onBack: () -> Unit, done: () -> Unit) {
  val haptics = LocalHaptics.current
  val kind = tr(editor.recipe.kind.words)
  var picked by rememberSaveable { mutableStateOf<Part?>(null) }
  var asksToDelete by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(editor, editor.wanted) { editor.look() }
  val isAboutPerson = editor.recipe.kind == CreationWhen.Person
  val person = people.find(editor.recipe.person)
  LaunchedEffect(people, isAboutPerson) { if (isAboutPerson) people.load() }
  // Of a rule that had one already.
  LaunchedEffect(person) { if (person != null && editor.personName == null) editor.choose(person.ref.id, person.name) }
  FormPage(Modifier.testTag("creation-rule-page"), tr(if (editor.isNew) S.creation_rule_new else S.creation_rule_edit), onBack) {
    (editor.problem ?: model.problem)?.let { Problem(tr(it), Modifier.testTag("creation-rule-problem")) }
    Group {
      Choice(S.creation_rule_when, kind, "creation-rule-when") { picked = Part.When }
      if (isAboutPerson) ActionRow(
        null, tr(S.creation_rule_person), "creation-rule-person", sub = person?.let { nameOf(it) } ?: tr(S.select_person),
        trailing = { if (person != null) model.ports.Face(person, 40.dp) else Icon(Icons.Person, null) }, onClick = pickPerson,
      )
    }
    if (editor.recipe.kind == CreationWhen.Words) OutlinedTextField(
      editor.recipe.words.orEmpty(), { editor.recipe = editor.recipe.copy(words = it.take(CreationRule.LONGEST_WORDS)) },
      Modifier.fillMaxWidth().testTag("creation-rule-words"), label = { Text(tr(S.creation_rule_words)) }, placeholder = { Text(tr(S.creation_rule_words_example)) },
      singleLine = true, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    )
    Group {
      Choice(S.creation_rule_make, tr(editor.recipe.make.words), "creation-rule-make") { picked = Part.Make }
      Choice(S.creation_rule_look, tr(editor.recipe.look.words), "creation-rule-look") { picked = Part.Look }
      Choice(S.creation_rule_often, tr(editor.often.words), "creation-rule-often") { picked = Part.Often }
    }
    OutlinedTextField(
      editor.name, { editor.name = it.take(CreationRule.LONGEST_NAME) }, Modifier.fillMaxWidth().testTag("creation-rule-name"),
      label = { Text(tr(S.name)) }, placeholder = { Text(editor.finalName(kind)) }, singleLine = true,
      keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    )
    Column {
      GroupHeading(tr(S.creation_rule_preview))
      Preview(editor)
    }
    MainButton(
      tr(S.save),
      {
        // It is saved also when the page is left meanwhile.
        model.ports.scope.launch {
          val saved = editor.save(kind) ?: return@launch
          model.put(saved)
          done()
        }
      },
      Modifier.testTag("creation-rule-save"), enabled = editor.canSave, busy = editor.isSaving,
    )
    if (editor.rule != null) DangerButton(tr(S.delete), { asksToDelete = true }, Modifier.testTag("creation-rule-delete"), icon = Icons.Delete)
  }
  LaunchedEffect(editor.problem) { if (editor.problem != null) haptics.play(Haptic.Reject) }
  picked?.let { part -> PartSheet(part, editor) { picked = null } }
  val rule = editor.rule
  if (asksToDelete && rule != null) Confirm(
    tr(S.creation_rule_delete_confirm, "name" to rule.name), "", tr(S.delete),
    {
      asksToDelete = false
      model.ports.scope.launch {
        model.delete(rule)
        if (model.problem == null) done()
      }
    },
    { asksToDelete = false }, danger = true,
  )
}

@Composable
private fun Choice(title: StringKey, value: String, tag: String, open: () -> Unit) =
  ActionRow(null, tr(title), tag, sub = value, trailing = { Icon(Icons.ArrowDropDown, null) }, onClick = open)

@Composable
private fun PartSheet(part: Part, editor: RuleEditor, close: () -> Unit) {
  val recipe = editor.recipe
  when (part) {
    Part.When -> PartSheet(S.creation_rule_when, CreationWhen.entries, recipe.kind, { it.words }, { it.id }, close) { editor.recipe = recipe.waitingFor(it) }
    Part.Make -> PartSheet(S.creation_rule_make, CreationMake.of(recipe.kind), recipe.make, { it.words }, { it.id }, close) { editor.recipe = recipe.copy(make = it) }
    Part.Look -> PartSheet(S.creation_rule_look, CreationLook.entries, recipe.look, { it.words }, { it.id }, close) { editor.recipe = recipe.copy(look = it) }
    Part.Often -> PartSheet(S.creation_rule_often, CreationOften.entries, editor.often, { it.words }, { it.id }, close) { editor.often = it }
  }
}

@Composable
private fun <T> PartSheet(title: StringKey, all: List<T>, now: T, words: (T) -> StringKey, tag: (T) -> String, close: () -> Unit, pick: (T) -> Unit) {
  val strings = LocalStrings.current
  ChoiceSheet(
    tr(title), all, { strings.get(words(it)) },
    {
      pick(it)
      close()
    },
    close, selected = now, tag = tag,
  )
}

@Composable
private fun Preview(editor: RuleEditor) = Box(Modifier.fillMaxWidth().testTag("creation-rule-preview"), Alignment.Center) {
  val preview = editor.preview
  var image by remember(editor) { mutableStateOf<Bitmap?>(null) }
  if (preview is RuleEditor.Preview.Found) {
    // The one before stays until the next is drawn.
    LaunchedEffect(preview.picture) { editor.draw(preview.picture)?.let { image = it } }
    CreationArt(image, tr(S.creation_rule_preview), Modifier.widthIn(max = 420.dp))
    return@Box
  }
  LaunchedEffect(Unit) { image = null }
  Box(
    Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(2f).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHighest),
    Alignment.Center,
  ) {
    when (preview) {
      RuleEditor.Preview.Looking -> CircularProgressIndicator(Modifier.size(32.dp))
      RuleEditor.Preview.Nothing -> Text(tr(S.creation_rule_preview_none), Modifier.padding(24.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
      else -> Unit
    }
  }
}

@Composable
private fun nameOf(person: Person): String = if (person.hasName) person.name else tr(S.no_name)

@Composable
private fun PersonPage(ports: CreationPorts, people: RulePeople, onBack: () -> Unit, choose: (Person) -> Unit) {
  var text by rememberSaveable { mutableStateOf("") }
  LaunchedEffect(people) { people.load() }
  LargePage(tr(S.select_person), onBack, Modifier.testTag("creation-people")) {
    val shown = people.named(text)
    LazyVerticalGrid(
      GridCells.Adaptive(88.dp), Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).imePadding(),
      contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = largePageTop(), bottom = largePageBottom()),
      verticalArrangement = Arrangement.spacedBy(18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item("search", { GridItemSpan(maxLineSpan) }) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
          OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth().testTag("creation-people-search"), placeholder = { Text(tr(S.filter_search_people)) },
            leadingIcon = { Icon(Icons.Search, null) }, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
          )
          people.problem?.let { Problem(tr(it)) }
          if (people.all == null && people.problem == null) LoadingSpinner(Modifier.padding(top = 40.dp))
          if (people.all != null && shown.isEmpty()) Text(tr(S.no_people_found), Modifier.fillMaxWidth().padding(top = 40.dp), textAlign = TextAlign.Center)
        }
      }
      items(shown, { "${it.ref.id}" }) { PersonCell(ports, it) { choose(it) } }
    }
  }
}

@Composable
private fun PersonCell(ports: CreationPorts, person: Person, choose: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  Column(
    Modifier.testTag("creation-person:${person.ref.id}").focusRing(source, MaterialTheme.shapes.medium).pressed(source, Press.Tile)
      .clickable(source, null, role = Role.Button, onClick = choose),
    Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
  ) {
    ports.Face(person, 76.dp)
    Text(
      nameOf(person), color = if (person.hasName) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
      maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
    )
  }
}
