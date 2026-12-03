package de.opennoodle.gallery.feature.connect

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.core.view.WindowCompat
import de.opennoodle.gallery.ui.design.theme.Brand
import de.opennoodle.gallery.ui.design.theme.BrandTheme
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.VersionMismatch
import de.opennoodle.gallery.ui.design.components.AnswerCard
import de.opennoodle.gallery.ui.design.components.Appearing
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Problem as SaidProblem
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.StepColumn
import de.opennoodle.gallery.ui.design.components.StepSlide
import de.opennoodle.gallery.ui.design.components.StepTitle
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.caution
import de.opennoodle.gallery.ui.design.theme.good
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

/**
 * [pending] is where a link wanted to go before there was a session; [expired] when the server ended the last one. [offline]: this
 * phone has no network.
 */
data class ConnectFrame(val appName: String, val version: String, val pending: Route? = null, val expired: Boolean = false, val offline: Boolean = false)

interface ConnectActions {
  fun setAddress(text: String)
  fun find()
  fun setEmail(text: String)
  fun password(password: String)
  fun oauth()
  fun demo()
  fun retryOptions()
  fun changePassword(current: String, new: String)
  fun answer(yes: Boolean)
  fun dismiss()
  fun back()
  fun openSettings()
}

private val Step.order: Int
  get() = when (this) {
    Step.Address -> 0
    is Step.Login -> 1
    is Step.ChangePassword -> 2
  }

/**
 * Signing in, on the brand's page: dark in every theme, the logo blooming into it once while the app runs ([intro], which
 * [ConnectModel] holds).
 */
@Composable
fun ConnectScreen(frame: ConnectFrame, state: ConnectState, actions: ConnectActions, modifier: Modifier = Modifier, intro: Intro = remember { Intro() }) {
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  LaunchedEffect(state.problem) { if (state.problem != null) haptics.play(Haptic.Reject) }
  remember(intro) { intro.also { it.begin(frame.expired, state.step == Step.Address, policy.reduced) } }
  IntroClock(intro, policy.reduced)
  LightBarIcons()
  BrandTheme { CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { Box(modifier.fillMaxSize().background(Brand.ink).pointerInput(intro) {
    // Taps go through once the form is there; before that, a touch ends the intro at once.
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      if (intro.at < FORM_AT) {
        intro.finish()
        down.consume()
      }
    }
  }) { BoxWithConstraints(Modifier.fillMaxSize()) {
    val density = LocalDensity.current
    val side = maxWidth >= 720.dp || maxWidth > maxHeight && maxHeight < 520.dp
    val typing = WindowInsets.ime.getBottom(density) > 0
    val top = WindowInsets.safeDrawing.getTop(density).toFloat()
    val large = density.fontScale > 1.4f
    val address = state.step == Step.Address
    val again = if (frame.expired && address) tr(S.connect_again) else null
    val measurer = rememberTextMeasurer()
    val nameHeight = remember(frame.appName, measurer) { measurer.measure(frame.appName, Brand.name).size.height.toFloat() }
    val w = constraints.maxWidth.toFloat()
    val h = constraints.maxHeight.toFloat()
    val pane = if (side) w * .8f / 1.8f else w
    // The start pane's middle: on the right in a right-to-left language.
    val middle = if (side && LocalLayoutDirection.current == LayoutDirection.Rtl) w - pane / 2 else pane / 2
    fun Number.dp() = this.toFloat() * density.density
    // Where the logo and the name rest; typing, or a later step, takes them up and makes them small.
    val rest = if (side) {
      val logo = Offset(middle, h / 2 - (27.dp() + nameHeight) / 2)
      Place(logo, 82.dp(), logo.y + 41.dp() + 27.dp(), 1f)
    } else {
      val name = h * .3f
      Place(Offset(w / 2, name - 68.dp()), 82.dp(), name, 1f)
    }
    val small = Place(Offset(w / 2, top + 44.dp()), 50.dp(), top + 78.dp(), .6f)
    val corner = Place(Offset(w / 2, top + 32.dp()), 40.dp(), top + 52.dp(), .6f)
    val toSmall = animateFloatAsState(if (!side && (typing || large)) 1f else 0f, policy.movement(Spring.ChromeOut), label = "small")
    val toCorner = animateFloatAsState(if (!side && !address) 1f else 0f, policy.movement(Spring.ChromeOut), label = "corner")
    val place = remember(rest, small, corner) { derivedStateOf { lerp(lerp(rest, small, toSmall.value), corner, toCorner.value) } }
    val nameAlpha = remember(side) { derivedStateOf { if (side) 1f else 1f - toCorner.value } }
    val start = Offset(middle, h / 2)
    BloomLight(intro, start, if (side) start else Offset(w / 2, h * .3f))
    // Over the light only: the logo, the name and the form stay clean.
    Grain()
    BloomMark(intro, start, place)
    BloomName(intro, frame.appName, again, pane - 48.dp(), place, nameAlpha)
    if (side) {
      Row(Modifier.fillMaxSize()) {
        Spacer(Modifier.weight(.8f))
        Box(Modifier.weight(1f).fillMaxHeight()) { Steps(frame, state, actions, intro, 0.dp) }
      }
    } else {
      // Above the form: the name, and under it that the session ended. Large text needs the room, and so does typing.
      val room = with(density) {
        when {
          !address -> (top + 64.dp()).toDp()
          typing || large -> 0.dp
          else -> (rest.nameTop + nameHeight + (if (again != null) 34.dp() else 0f) + 12.dp()).toDp()
        }
      }
      val art by animateDpAsState(room, policy.movement(Spring.ChromeOut), label = "art")
      Steps(frame, state, actions, intro, art.coerceAtLeast(0.dp))
    }
    val backdrop = Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = .72f), CircleShape)
    val edge = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(horizontal = 6.dp, vertical = 4.dp)
    if (state.step != Step.Address) Box(edge) { RoundButton(Icons.Back, tr(S.back), "back", backdrop, onClick = actions::back) }
    // Reachable before signing in, too.
    if (state.step == Step.Address && !typing) Box(edge.align(Alignment.TopEnd).graphicsLayer { alpha = intro.form(0) }) {
      RoundButton(Icons.Settings, tr(S.settings), "settings", backdrop, onClick = actions::openSettings)
    }
  } }
  Questions(state, actions)
  } }
}

@Composable
private fun Questions(state: ConnectState, actions: ConnectActions) {
  when (val question = state.question) {
    is Question.Redirect -> Confirm(
      tr(S.warning), tr(S.connect_redirect, "from" to question.from, "to" to question.to), tr(S.`continue`),
      { actions.answer(true) }, actions::dismiss,
    )
    is Question.SameServer -> Confirm(
      tr(S.connect_same_server), tr(S.connect_same_server_text, "user" to question.user, "address" to question.address),
      tr(S.connect_same_server_yes), { actions.answer(true) }, actions::dismiss,
      tr(S.connect_same_server_no), { actions.answer(false) },
    )
    // The same question, and the same answers, as in the networking settings.
    is Question.PlainHttp -> {
      val title = tr(S.connect_http_title)
      val text = tr(S.connect_http_warning, "server" to question.server)
      if (state.step == Step.Address) {
        Confirm(title, text, tr(S.connect_go_anyway), { actions.answer(true) }, actions::dismiss, tr(S.connect_try_https), {
          actions.dismiss()
          actions.setAddress("https://" + state.address.trim().removePrefix("http://"))
          actions.find()
        })
      } else {
        Confirm(title, text, tr(S.connect_go_anyway), { actions.answer(true) }, actions::dismiss)
      }
    }
    null -> Unit
  }
}

@Composable
private fun Steps(frame: ConnectFrame, state: ConnectState, actions: ConnectActions, intro: Intro, above: Dp) {
  StepSlide(state.step, { it.order }, key = { it.order }) { step ->
    StepColumn(above, bottom = step == Step.Address && above > 0.dp) {
      when (step) {
        Step.Address -> Address(frame, state, actions, intro)
        is Step.Login -> Login(frame, state, step, actions)
        is Step.ChangePassword -> ChangePassword(state, step, actions)
      }
    }
  }
}

@Composable
private fun Address(frame: ConnectFrame, state: ConnectState, actions: ConnectActions, intro: Intro) {
  val focus = LocalFocusManager.current
  val colors = MaterialTheme.colorScheme
  // The name above is the title; each part rises into place as the intro ends.
  Column(Modifier.arrive(intro, 0)) {
    Pending(frame)
    // There is nothing to show yet, so it says so and goes on by itself.
    Appearing(if (frame.offline) tr(S.connect_offline) to tr(S.connect_offline_text) else null) { (title, text) ->
      AnswerCard(Icons.CloudOff, colors.onSurfaceVariant, title, text, Modifier.padding(bottom = 12.dp).testTag("offline"))
    }
  }
  val find = {
    focus.clearFocus()
    actions.find()
  }
  Column(Modifier.arrive(intro, 0)) {
    Field(
      state.address, actions::setAddress, tr(S.connect_server), Icons.Server, "address",
      placeholder = tr(S.login_form_endpoint_hint), type = KeyboardType.Uri, action = ImeAction.Go, onAction = find,
    )
    Problem(state, actions)
  }
  MainButton(tr(S.next), find, Modifier.arrive(intro, 1).heightIn(min = 56.dp).testTag("next"), state.busy == null, state.busy == Busy.Find, colors = Brand.button)
  FlowRow(Modifier.arrive(intro, 2).fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceBetween) {
    QuietButton(tr(S.connect_more), "more-options", onClick = actions::openSettings)
    QuietButton(tr(S.login_form_try_demo), "demo", enabled = state.busy == null && !frame.offline, onClick = actions::demo)
  }
  Text(
    "${tr(S.server_info_box_app_version)} ${frame.version}", Modifier.fillMaxWidth().padding(top = 8.dp).graphicsLayer { alpha = intro.version() }, color = colors.onSurface.copy(alpha = .35f),
    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
  )
}

/** Rises 22 dp into place and appears, the [index]th part of the form. */
private fun Modifier.arrive(intro: Intro, index: Int) = graphicsLayer {
  val p = intro.form(index)
  alpha = p
  translationY = (1 - p) * 22.dp.toPx()
}

/** This page is always dark, so the bars' icons are light while it is up. */
@Composable
private fun LightBarIcons() {
  val view = LocalView.current
  DisposableEffect(view) {
    val window = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.window
    val bars = window?.let { WindowCompat.getInsetsController(it, view) }
    val status = bars?.isAppearanceLightStatusBars
    val navigation = bars?.isAppearanceLightNavigationBars
    bars?.isAppearanceLightStatusBars = false
    bars?.isAppearanceLightNavigationBars = false
    onDispose {
      if (status != null) bars.isAppearanceLightStatusBars = status
      if (navigation != null) bars.isAppearanceLightNavigationBars = navigation
    }
  }
}

@Composable
private fun Pending(frame: ConnectFrame) {
  frame.pending?.let { Text(tr(S.to_login), Modifier.padding(bottom = 12.dp).testTag("pending:$it"), style = MaterialTheme.typography.titleMedium) }
}

/** Only so long as nobody says otherwise: what a server of another kind lacks is hidden. */
@Composable
private fun About(step: Step.Login) {
  val colors = MaterialTheme.colorScheme
  val place = Modifier.padding(bottom = 12.dp)
  when (step.mismatch) {
    VersionMismatch.AppTooOld -> AnswerCard(StatusIcons.Update, colors.caution, tr(S.connect_app_too_old), null, place.testTag("app-too-old"))
    VersionMismatch.ServerTooOld -> AnswerCard(StatusIcons.History, colors.caution, tr(S.connect_server_too_old), null, place.testTag("server-too-old"))
    null -> when (step.kind) {
      ServerKind.Immich -> AnswerCard(StatusIcons.Info, colors.onSurfaceVariant, tr(S.connect_immich, "name" to "Immich"), tr(S.connect_immich_text), place.testTag("immich"))
      ServerKind.Older -> AnswerCard(StatusIcons.History, colors.onSurfaceVariant, tr(S.connect_older), tr(S.connect_older_text, "version" to step.version.orEmpty()), place.testTag("older"))
      ServerKind.Same -> Unit
    }
  }
}

@Composable
private fun Login(frame: ConnectFrame, state: ConnectState, step: Step.Login, actions: ConnectActions) {
  if (frame.expired) StepTitle(tr(S.connect_again), tr(S.connect_again_text)) else StepTitle(tr(S.connect_sign_in), tr(S.connect_sign_in_text))
  Pending(frame)
  ServerChip(step.address, actions::back)
  About(step)
  if (state.passwordChanged) AnswerCard(Icons.Check, MaterialTheme.colorScheme.good, tr(S.login_password_changed_success), null, Modifier.padding(bottom = 12.dp))
  step.message?.let { Text(it, Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyLarge) }
  if (step.unknown) AnswerCard(StatusIcons.Info, MaterialTheme.colorScheme.caution, tr(S.connect_sign_in_options_unknown), null, Modifier.padding(bottom = 12.dp)) {
    QuietButton(tr(S.retry), "retry", enabled = state.busy == null, onClick = actions::retryOptions)
  }
  // Its own wording, and before the password: whoever has it will want it.
  step.oauth?.let { MainButton(it, actions::oauth, Modifier.heightIn(min = 56.dp).testTag("oauth"), state.busy == null, state.busy == Busy.OAuth, icon = StatusIcons.Key, colors = Brand.button) }
  if (step.password && step.oauth != null) Row(Modifier.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
    HorizontalDivider(Modifier.weight(1f))
    Text(tr(S.connect_or_password), Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    HorizontalDivider(Modifier.weight(1f))
  }
  if (step.password) {
    PasswordForm(state, step, actions)
  } else {
    Problem(state, actions)
  }
  if (!step.password && step.oauth == null) AnswerCard(StatusIcons.Lock, MaterialTheme.colorScheme.caution, tr(S.login_disabled), null, Modifier.testTag("disabled"))
}

@Composable
private fun PasswordForm(state: ConnectState, step: Step.Login, actions: ConnectActions) {
  var password by remember { mutableStateOf("") }
  val autofill = LocalAutofillManager.current
  val problem = when (ConnectModel.emailError(state.email)) {
    InvalidEmail.TrailingSpace -> tr(S.login_form_err_trailing_whitespace)
    InvalidEmail.LeadingSpace -> tr(S.login_form_err_leading_whitespace)
    InvalidEmail.NoEmail -> tr(S.login_form_err_invalid_email)
    null -> null
  }
  val submit = {
    autofill?.commit()
    actions.password(password)
  }
  Field(
    state.email, actions::setEmail, tr(S.email), StatusIcons.At, "email", placeholder = tr(S.login_form_email_hint), problem = problem,
    type = KeyboardType.Email, content = ContentType.EmailAddress + ContentType.Username,
  )
  Password(password, { password = it }, tr(S.password), "password", ContentType.Password, ImeAction.Go, submit)
  Problem(state, actions)
  if (step.oauth != null) SecondButton(tr(S.login), submit, Modifier.testTag("login"), state.busy == null && problem == null, state.busy == Busy.Password)
  else MainButton(tr(S.login), submit, Modifier.heightIn(min = 56.dp).testTag("login"), state.busy == null && problem == null, state.busy == Busy.Password, colors = Brand.button)
}

/** Which server, and whether what is said to it is private. Leads back to its address. */
@Composable
private fun ServerChip(address: String, onChange: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val open = address.startsWith("http://")
  Row(
    Modifier.padding(bottom = 16.dp).clip(CircleShape).background(colors.surfaceContainerHigh).clickable(role = Role.Button, onClickLabel = tr(S.connect_change_server), onClick = onChange)
      .heightIn(min = 48.dp).padding(start = 14.dp, end = 16.dp).testTag("server"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(if (open) StatusIcons.LockOpen else StatusIcons.Lock, if (open) tr(S.connect_http_title) else null, Modifier.size(17.dp), tint = if (open) colors.caution else colors.good)
    Text(
      address, Modifier.weight(1f, false).padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
      style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr, fontWeight = FontWeight.Medium),
    )
    Icon(StatusIcons.Edit, null, Modifier.padding(start = 10.dp).size(16.dp), tint = colors.onSurfaceVariant)
  }
}

@Composable
private fun ChangePassword(state: ConnectState, step: Step.ChangePassword, actions: ConnectActions) {
  var current by remember { mutableStateOf("") }
  var new by remember { mutableStateOf("") }
  var again by remember { mutableStateOf("") }
  val mismatch = if (again.isNotEmpty() && again != new) tr(S.change_password_form_password_mismatch) else null
  StepTitle(tr(S.change_password), tr(S.change_password_form_description, "name" to step.name))
  Password(current, { current = it }, tr(S.password), "current", ContentType.Password)
  Password(new, { new = it }, tr(S.change_password_form_new_password), "new", ContentType.NewPassword)
  val ready = state.busy == null && new.isNotEmpty() && again == new
  val submit = { if (ready) actions.changePassword(current, new) }
  Password(again, { again = it }, tr(S.change_password_form_confirm_password), "again", ContentType.NewPassword, ImeAction.Go, submit, mismatch)
  Problem(state, actions)
  MainButton(tr(S.change_password), submit, Modifier.heightIn(min = 56.dp).testTag("change"), ready, state.busy == Busy.ChangePassword, colors = Brand.button)
}

/** What went wrong, in the place where it did. */
@Composable
private fun Problem(state: ConnectState, actions: ConnectActions) {
  val colors = MaterialTheme.colorScheme
  Appearing(state.problem) { problem ->
    val host = state.address.trim().removePrefix("https://").removePrefix("http://").substringBefore('/')
    val place = Modifier.padding(bottom = 12.dp).testTag("problem")
    val reason = (problem as? Problem.Find)?.reason
    val text = words(problem)
    when {
      reason == FindResult.Reason.Unreachable || problem == Problem.Unreachable && host.isNotEmpty() ->
        AnswerCard(Icons.CloudOff, colors.error, tr(S.connect_no_answer, "server" to host), tr(S.connect_no_answer_text), place)
      reason == FindResult.Reason.Handshake -> AnswerCard(StatusIcons.Lock, colors.caution, tr(S.connect_handshake_title), tr(S.connect_handshake), place) {
        QuietButton(tr(S.connect_certificate), "certificate", onClick = actions::openSettings)
      }
      reason == FindResult.Reason.NotAServer -> AnswerCard(Icons.Server, colors.error, tr(S.connect_not_a_server), null, place)
      else -> SaidProblem(text, place.fillMaxWidth())
    }
  }
}

@Composable
private fun words(problem: Problem): String = when (problem) {
  Problem.EmptyAddress -> tr(S.login_form_server_empty)
  is Problem.Find -> when (problem.reason) {
    FindResult.Reason.InvalidAddress -> tr(S.login_form_err_invalid_url)
    FindResult.Reason.Unreachable -> tr(S.login_form_server_error)
    FindResult.Reason.Handshake -> tr(S.connect_handshake)
    FindResult.Reason.NotAServer -> tr(S.connect_not_a_server)
  }
  is Problem.Refused -> problem.message ?: tr(S.login_form_failed_login)
  Problem.Unreachable -> tr(S.login_form_server_error)
  Problem.WrongPassword -> tr(S.login_form_failed_login)
  Problem.Demo -> tr(S.login_form_failed_demo_login)
  Problem.OAuthOff -> tr(S.login_form_failed_get_oauth_server_disable)
  Problem.OAuthUnreachable -> tr(S.login_form_failed_get_oauth_server_config)
  is Problem.OAuth -> problem.message ?: tr(S.connect_oauth_failed)
  Problem.NoBrowser -> tr(S.connect_no_browser)
  Problem.NotSaved -> tr(S.connect_sign_in_not_saved)
  is Problem.PasswordNotChanged -> problem.message ?: tr(S.login_password_changed_error)
}

@Composable
private fun Password(
  value: String,
  onChange: (String) -> Unit,
  label: String,
  tag: String,
  content: ContentType,
  action: ImeAction = ImeAction.Next,
  onAction: (() -> Unit)? = null,
  problem: String? = null,
) {
  var shown by remember { mutableStateOf(false) }
  Field(
    value, onChange, label, StatusIcons.Password, tag, problem = problem, type = KeyboardType.Password, action = action, onAction = onAction, content = content,
    transformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
  ) {
    IconButton({ shown = !shown }) {
      Icon(if (shown) Icons.Hide else Icons.Show, tr(if (shown) S.hide_password else S.show_password))
    }
  }
}

@Composable
private fun Field(
  value: String,
  onChange: (String) -> Unit,
  label: String,
  icon: ImageVector,
  tag: String,
  placeholder: String? = null,
  problem: String? = null,
  type: KeyboardType = KeyboardType.Text,
  action: ImeAction = ImeAction.Next,
  onAction: (() -> Unit)? = null,
  content: ContentType? = null,
  transformation: VisualTransformation = VisualTransformation.None,
  trailing: (@Composable () -> Unit)? = null,
) {
  val colors = MaterialTheme.colorScheme
  TextField(
    value, onChange,
    Modifier.fillMaxWidth().border(1.dp, Brand.hairline, Brand.fieldShape).testTag(tag).semantics {
      content?.let { contentType = it }
      problem?.let { error(it) }
    },
    label = { Text(label) },
    placeholder = placeholder?.let { { Text(it) } },
    supportingText = problem?.let { { Text(it) } },
    isError = problem != null,
    leadingIcon = { Icon(icon, null) },
    trailingIcon = trailing,
    // Addresses, names and passwords are left to right in every language.
    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
    singleLine = true,
    shape = Brand.fieldShape,
    visualTransformation = transformation,
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = type, imeAction = action),
    keyboardActions = if (onAction == null) KeyboardActions.Default else KeyboardActions { onAction() },
    colors = TextFieldDefaults.colors(
      focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
      focusedContainerColor = Brand.fieldFocused, unfocusedContainerColor = Brand.fieldFill, errorContainerColor = colors.errorContainer.copy(alpha = .5f),
      unfocusedLabelColor = colors.onSurfaceVariant, focusedLabelColor = colors.onSurface, cursorColor = colors.onSurface,
    ),
  )
  Spacer(Modifier.height(10.dp))
}
