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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import de.opennoodle.gallery.core.model.isServerAway
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr

/**
 * The locked folder, or the question for the PIN. In no screenshot and no recents picture from the first frame on, and covered while
 * something else has the screen. Whoever owns [model] closes the folder in the background ([LockedModel.leave]). [isCovered]: see [LockedGuard].
 */
@Composable
fun LockedScreen(model: LockedModel, grid: LockedGrid, onBack: () -> Unit, modifier: Modifier = Modifier, isCovered: () -> Boolean = { false }) {
  val state by model.state.collectAsStateWithLifecycle()
  val messages = remember { SnackbarHostState() }
  LaunchedEffect(model) { model.enter() }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.hide() }
  LockedMessages(model, messages)
  val view = state.view
  OnBack(BackLayer.Details, LockedModel.canGoBack(view)) { model.back() }
  LockedGuard(true, model::touched, modifier, isCovered) {
    when (view) {
      LockedView.Open -> {
        val photos by model.photos.collectAsStateWithLifecycle()
        photos?.let { FolderPage(it, model, grid, messages, onBack) } ?: LockedPage(onBack, messages) { }
      }
      LockedView.Checking -> LockedPage(onBack, messages) { LoadingSpinner(Modifier.testTag("checking")) }
      is LockedView.Missing -> LockedPage(onBack, messages) { Missing(view.error, model::retry) }
      is LockedView.Pin -> LockedPage({ if (LockedModel.canGoBack(view)) model.back() else onBack() }, messages) { Pin(view, state.facts?.hasPassword == true, model) }
      is LockedView.Reset -> LockedPage({ model.back() }, messages, title = tr(S.reset_pin_code)) { Reset(view, model) }
    }
  }
}

/**
 * [content] is kept as secret as the folder's page while [on]: in no screenshot and no recents picture, covered while something else
 * has the screen, and every touch is use of the folder. For the page, and for what shows its photos over it. [isCovered], a snapshot
 * state: covered with nothing in front, because the folder is about to close.
 */
@Composable
fun LockedGuard(on: Boolean, onTouched: () -> Unit, modifier: Modifier = Modifier, isCovered: () -> Boolean = { false }, content: @Composable () -> Unit) {
  if (on) SecureWindow()
  val touched by rememberUpdatedState(onTouched)
  val touches = if (!on) Modifier else Modifier.pointerInput(Unit) {
    awaitEachGesture {
      awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      touched()
    }
  }
  Box(modifier.fillMaxSize().then(touches)) {
    content()
    if (on) Cover(isCovered)
  }
}

/** Another window is in front: the system's questions, a menu of recents. Nothing is read over its edge. */
@Composable
private fun Cover(isCovered: () -> Boolean) {
  val owner = LocalLifecycleOwner.current
  val lifecycle by owner.lifecycle.currentStateFlow.collectAsState()
  if (isCovered() || !lifecycle.isAtLeast(Lifecycle.State.RESUMED)) {
    Surface(Modifier.fillMaxSize().testTag("covered"), color = MaterialTheme.colorScheme.surface) { }
  }
}

/** The large title of every page, with what it says in toasts over the bottom. */
@Composable
internal fun LockedPage(
  onBack: () -> Unit, messages: SnackbarHostState, modifier: Modifier = Modifier, title: String = tr(S.locked_folder),
  actions: @Composable RowScope.() -> Unit = {}, content: @Composable BoxScope.() -> Unit,
) {
  LargePage(title, onBack, modifier, actions) {
    Box(
      Modifier.fillMaxSize().padding(top = largePageTop()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
      content = content,
    )
    ToastHost(messages, Modifier.align(Alignment.BottomCenter).imePadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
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
    error.isServerAway -> LockedNote(Icons.CloudOff, tr(S.offline), tr(S.locked_folder_needs_server), "offline", onRetry)
    else -> LockedNote(Icons.Warning, tr(S.errors_something_went_wrong), null, "failed", onRetry)
  }
}

/** An empty or failed page, said aloud; [onRetry] when trying again can help. */
@Composable
internal fun LockedNote(icon: ImageVector, title: String, text: String?, tag: String, onRetry: (() -> Unit)? = null) {
  EmptyState(
    // EmptyState's own part is tagged "empty" already.
    icon, title, text, (if (tag == "empty") Modifier else Modifier.testTag(tag)).semantics { liveRegion = LiveRegionMode.Polite },
    action = onRetry?.let { tr(S.retry) }, actionTag = "retry", onAction = { onRetry?.invoke() },
  )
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
  if (hasBiometrics) QuietButton(tr(S.use_biometric), "biometrics", enabled = !busy, onClick = model::useBiometrics)
  // Without a password only an administrator resets it.
  if (hasPassword) QuietButton(tr(S.forgot_pin_code_question), "forgot", enabled = !busy, onClick = model::resetPin)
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
    Modifier.align(Alignment.TopCenter).widthIn(max = 528.dp).fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 24.dp, vertical = 16.dp).testTag("reset"),
    Arrangement.spacedBy(16.dp),
  ) {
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
    RoundButton(LockedIcons.More, tr(S.more), "more") { open = true }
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
