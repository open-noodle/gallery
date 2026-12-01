package de.opennoodle.gallery.feature.locked

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr

/**
 * The locked folder, or the question for the PIN. In no screenshot and no recents picture from the first frame on, and covered while
 * something else has the screen. Whoever owns [model] closes the folder in the background ([LockedModel.leave]).
 */
@Composable
fun LockedScreen(model: LockedModel, grid: LockedGrid, onBack: () -> Unit, modifier: Modifier = Modifier) {
  SecureWindow()
  val state by model.state.collectAsStateWithLifecycle()
  val messages = remember { SnackbarHostState() }
  LaunchedEffect(model) { model.enter() }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.hide() }
  LockedMessages(model, messages)
  val view = state.view
  OnBack(BackLayer.Details, LockedModel.canGoBack(view)) { model.back() }
  Box(
    modifier.fillMaxSize().pointerInput(model) {
      awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        model.touched()
      }
    },
  ) {
    when (view) {
      LockedView.Open -> {
        val photos by model.photos.collectAsStateWithLifecycle()
        photos?.let { FolderPage(it, model, grid, messages, onBack) } ?: LockedPage(onBack, messages) { }
      }
      LockedView.Checking -> LockedPage(onBack, messages) {
        CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("checking"))
      }
      is LockedView.Missing -> LockedPage(onBack, messages) { Missing(view.error, model::retry) }
      is LockedView.Pin -> LockedPage({ if (LockedModel.canGoBack(view)) model.back() else onBack() }, messages) { Pin(view, state.facts?.hasPassword == true, model) }
      is LockedView.Reset -> LockedPage({ model.back() }, messages) { Reset(view, model) }
    }
    Cover()
  }
}

/** Another window is in front: the system's questions, a menu of recents. Nothing is read over its edge. */
@Composable
private fun Cover() {
  val owner = LocalLifecycleOwner.current
  val lifecycle by owner.lifecycle.currentStateFlow.collectAsStateWithLifecycle(owner)
  if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED)) {
    Surface(Modifier.fillMaxSize().testTag("covered"), color = MaterialTheme.colorScheme.surface) { }
  }
}

@Composable
internal fun LockedPage(
  onBack: () -> Unit, messages: SnackbarHostState, modifier: Modifier = Modifier, title: String = tr(S.locked_folder), close: Boolean = false,
  actions: @Composable RowScope.() -> Unit = {}, content: @Composable BoxScope.() -> Unit,
) {
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Box {
      Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))) {
        Row(
          Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 8.dp, bottom = 4.dp).heightIn(min = 56.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
        ) {
          IconButton(onBack, Modifier.size(48.dp).testTag("back")) { Icon(if (close) Icons.Close else Icons.Back, tr(if (close) S.close else S.back)) }
          Text(title, Modifier.weight(1f).padding(start = 4.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
          actions()
        }
        Box(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)), content = content)
      }
      SnackbarHost(messages, Modifier.align(Alignment.BottomCenter).imePadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
    }
  }
}

@Composable
private fun LockedMessages(model: LockedModel, host: SnackbarHostState) {
  val texts = rememberUpdatedState(LockedMessage.entries.associateWith { tr(textOf(it)) })
  LaunchedEffect(model) { model.messages.collect { host.showSnackbar(texts.value.getValue(it)) } }
}

private fun textOf(message: LockedMessage): StringKey = when (message) {
  LockedMessage.PinMade -> S.pin_code_setup_successfully
  LockedMessage.PinChanged -> S.pin_code_changed_successfully
  LockedMessage.PinReset -> S.pin_code_reset_successfully
  LockedMessage.BiometricsOn -> S.biometric_auth_enabled
  LockedMessage.BiometricsFailed -> S.failed_to_authenticate
  LockedMessage.BiometricsLockedOut -> S.biometric_locked_out
  LockedMessage.BiometricsUnavailable -> S.biometric_not_available
}

@Composable
private fun Missing(error: AppError, onRetry: () -> Unit) {
  when {
    error == AppError.Unsupported -> LockedNote(LockedIcons.Lock, tr(S.locked_folder_server_too_old), null, "unsupported")
    error.isServerAway -> LockedNote(Icons.CloudOff, tr(S.offline), tr(S.locked_folder_needs_server), "offline") { Retry(onRetry) }
    else -> LockedNote(Icons.Warning, tr(S.errors_something_went_wrong), null, "failed") { Retry(onRetry) }
  }
}

@Composable
private fun Retry(onRetry: () -> Unit) = OutlinedButton(onRetry, Modifier.heightIn(min = 48.dp).testTag("retry")) { Text(tr(S.retry)) }

@Composable
internal fun LockedNote(icon: ImageVector, title: String, text: String?, tag: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
  Column(
    modifier.fillMaxSize().testTag(tag).verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 40.dp), Arrangement.Center, Alignment.CenterHorizontally,
  ) {
    Box(Modifier.size(88.dp).clip(RoundedCornerShape(30.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) {
      Icon(icon, null, Modifier.size(38.dp), tint = MaterialTheme.colorScheme.primary)
    }
    Column(Modifier.widthIn(max = 380.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
      Text(title, Modifier.padding(top = 22.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
      if (text != null) Text(text, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
    if (action != null) Box(Modifier.padding(top = 20.dp)) { action() }
  }
}

@Composable
private fun Pin(view: LockedView.Pin, hasPassword: Boolean, model: LockedModel) {
  val biometrics by model.biometricsState.collectAsStateWithLifecycle()
  val (title, text) = wordsOf(view.step)
  PinPad(
    if (view.step == PinStep.EnterForBiometrics) LockedIcons.Fingerprint else LockedIcons.Lock, title, text, view.digits,
    view.problem?.let { tr(textOf(it)) }, view.busy, model::digit, model::erase,
  ) {
    if (view.step == PinStep.Enter) Others(biometrics != BiometricsState.None, hasPassword, view.busy, model)
  }
}

@Composable
private fun ColumnScope.Others(hasBiometrics: Boolean, hasPassword: Boolean, busy: Boolean, model: LockedModel) {
  if (hasBiometrics) TextButton(model::useBiometrics, Modifier.heightIn(min = 48.dp).testTag("biometrics"), enabled = !busy) {
    Icon(LockedIcons.Fingerprint, null, Modifier.padding(end = 8.dp).size(24.dp))
    Text(tr(S.use_biometric), style = MaterialTheme.typography.labelLarge)
  }
  // Without a password only an administrator resets it.
  if (hasPassword) TextButton(model::resetPin, Modifier.heightIn(min = 48.dp).testTag("forgot"), enabled = !busy) { Text(tr(S.forgot_pin_code_question)) }
  else Text(
    tr(S.reset_pin_code_description), Modifier.widthIn(max = 360.dp).padding(top = 8.dp).testTag("ask-admin"), style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
  )
}

@Composable
private fun wordsOf(step: PinStep): Pair<String, String?> = when (step) {
  PinStep.Enter -> tr(S.enter_your_pin_code) to null
  PinStep.EnterForBiometrics -> tr(S.enable_biometric_auth_description) to null
  PinStep.New -> tr(S.setup_pin_code) to tr(S.new_pin_code_subtitle)
  PinStep.ConfirmNew, PinStep.ConfirmChange -> tr(S.confirm_new_pin_code) to null
  PinStep.Current -> tr(S.current_pin_code) to null
  PinStep.ChangeTo -> tr(S.new_pin_code) to null
}

private fun textOf(problem: PinProblem): StringKey = when (problem) {
  PinProblem.Wrong -> S.wrong_pin_code
  PinProblem.WrongPassword -> S.errors_unable_to_reset_pin_code
  PinProblem.NotTheSame -> S.pin_codes_do_not_match
  PinProblem.BiometricsChanged -> S.biometric_changed
  PinProblem.LockedOut -> S.biometric_locked_out
  PinProblem.AuthenticationFailed -> S.failed_to_authenticate
  PinProblem.Offline -> S.locked_folder_needs_server
  PinProblem.Failed -> S.errors_something_went_wrong
}

@Composable
private fun BoxScope.Reset(view: LockedView.Reset, model: LockedModel) {
  // In no saved state: it is a password.
  var password by remember { mutableStateOf("") }
  Column(
    Modifier.align(Alignment.TopCenter).widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 24.dp, vertical = 16.dp).testTag("reset"),
    Arrangement.spacedBy(16.dp),
  ) {
    Text(tr(S.reset_pin_code), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    Text(tr(S.reset_pin_code_with_password), color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(
      password, { password = it }, Modifier.fillMaxWidth().testTag("password"), enabled = !view.busy, label = { Text(tr(S.password)) }, singleLine = true,
      visualTransformation = PasswordVisualTransformation(), isError = view.problem != null,
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { model.reset(password) },
    )
    view.problem?.let { Problem(tr(textOf(it))) }
    MainButton(tr(S.reset_pin_code), { model.reset(password) }, Modifier.testTag("do-reset"), enabled = password.isNotEmpty(), busy = view.busy)
  }
}

/** What else there is to do about the PIN, from within the folder. */
@Composable
internal fun FolderMenu(model: LockedModel) {
  var open by remember { mutableStateOf(false) }
  val biometrics by model.biometricsState.collectAsStateWithLifecycle()
  fun choose(what: () -> Unit): () -> Unit = {
    open = false
    what()
  }
  Box {
    IconButton({ open = true }, Modifier.size(48.dp).testTag("more")) { Icon(LockedIcons.More, tr(S.more)) }
    DropdownMenu(open, { open = false }, Modifier.semantics { testTagsAsResourceId = true }) {
      DropdownMenuItem({ Text(tr(S.change_pin_code)) }, choose(model::changePin), Modifier.testTag("change"))
      if (model.state.collectAsStateWithLifecycle().value.facts?.hasPassword == true) {
        DropdownMenuItem({ Text(tr(S.reset_pin_code)) }, choose(model::resetPin), Modifier.testTag("menu-reset"))
      }
      when (biometrics) {
        BiometricsState.None -> Unit
        BiometricsState.Off -> DropdownMenuItem({ Text(tr(S.use_biometric)) }, choose { model.turnBiometrics(true) }, Modifier.testTag("biometrics-on"))
        BiometricsState.On -> DropdownMenuItem({ Text(tr(S.biometric_turn_off)) }, choose { model.turnBiometrics(false) }, Modifier.testTag("biometrics-off"))
      }
    }
  }
}
