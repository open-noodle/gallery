package de.opennoodle.gallery.feature.connect

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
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
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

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

/** Until the keyboard has gone and the card has its height. */
private const val SETTLES = 350L

private val Step.order: Int
  get() = when (this) {
    Step.Address -> 0
    is Step.Login -> 1
    is Step.ChangePassword -> 2
  }

@Composable
fun ConnectScreen(frame: ConnectFrame, state: ConnectState, actions: ConnectActions, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  LaunchedEffect(state.problem) { if (state.problem != null) haptics.play(Haptic.Reject) }
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { BoxWithConstraints(Modifier.fillMaxSize()) {
    val side = maxWidth >= 720.dp || maxWidth > maxHeight && maxHeight < 520.dp
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    // Large text needs the room.
    val room = if (typing || LocalDensity.current.fontScale > 1.4f) 0.dp else maxHeight * .4f
    if (side) {
      Row(Modifier.fillMaxSize()) {
        Tiles(Modifier.weight(.8f).fillMaxHeight(), side = true)
        Box(Modifier.weight(1f).fillMaxHeight()) { Steps(frame, state, actions, 0.dp) }
      }
    } else {
      val art by animateDpAsState(room, policy.movement(Spring.ChromeOut), label = "art")
      Tiles(Modifier.fillMaxWidth().height(art.coerceAtLeast(0.dp)), side = false)
      Steps(frame, state, actions, art.coerceAtLeast(0.dp))
    }
    val backdrop = Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = .72f), CircleShape)
    val corner = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(horizontal = 6.dp, vertical = 4.dp)
    if (state.step != Step.Address) Box(corner) { RoundButton(Icons.Back, tr(S.back), "back", backdrop, onClick = actions::back) }
    // Reachable before signing in, too.
    if (state.step == Step.Address && !typing) Box(corner.align(Alignment.TopEnd)) { RoundButton(Icons.Settings, tr(S.settings), "settings", backdrop, onClick = actions::openSettings) }
  } }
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
    is Question.PlainHttp, null -> Unit
  }
}

@Composable
private fun Steps(frame: ConnectFrame, state: ConnectState, actions: ConnectActions, above: Dp) {
  StepSlide(state.step, { it.order }, key = { it.order }) { step ->
    StepColumn(above) {
      when (step) {
        Step.Address -> Address(frame, state, actions)
        is Step.Login -> Login(frame, state, step, actions)
        is Step.ChangePassword -> ChangePassword(state, step, actions)
      }
    }
  }
}

/** The grid before there are photos in it: one color per tile, the cells and gaps of the timeline that follows. */
@Composable
private fun Tiles(modifier: Modifier, side: Boolean) {
  val policy = LocalMotionPolicy.current
  val surface = MaterialTheme.colorScheme.surface
  val dark = surface.luminance() < .5f
  val wave = remember { Animatable(0f) }
  LaunchedEffect(Unit) { policy.fading { wave.animateTo(1f, policy.fade(Duration.Wave)) } }
  // In the order of the rainbow, so the grid glows instead of looking like noise.
  val pool = remember(dark) {
    List(24) { k ->
      val hue = if (k < 10) 190f + k * 4.5f else if (k < 14) 240f + (k - 10) * 25f else (335f + (k - 14) * 6f) % 360f
      Color.hsv(hue, .2f + .26f * ((k * 7) % 9) / 9f, if (dark) .64f else .94f)
    }
  }
  Canvas(modifier.graphicsLayer { clip = true }.clearAndSetSemantics { }) {
    val columns = (size.width / 100.dp.toPx()).roundToInt().coerceAtLeast(2)
    val gap = 2.5.dp.toPx()
    val cell = (size.width - gap * (columns - 1)) / columns
    val corner = CornerRadius(8.dp.toPx())
    val rows = (size.height / (cell + gap)).toInt() + 1
    for (y in 0 until rows) for (x in 0 until columns) {
      val k = y * columns + x
      val at = (x + y * 1.3f) / (columns + rows * 1.3f)
      val shown = ((wave.value * 1.5f - at) / .5f).coerceIn(0f, 1f)
      if (shown <= 0f) continue
      val jitter = ((k * 37) % 11 - 5) * .012f
      val color = lerp(pool[((at + jitter).coerceIn(0f, .999f) * pool.size).toInt()], surface, .05f + .22f * ((k * 7) % 5) / 5f)
      val s = cell * (.9f + .1f * shown)
      drawRoundRect(color, Offset(x * (cell + gap) + (cell - s) / 2, y * (cell + gap) + (cell - s) / 2), Size(s, s), corner, alpha = shown)
    }
    if (side) drawRect(Brush.horizontalGradient(.5f to surface.copy(alpha = 0f), 1f to surface))
    else drawRect(Brush.verticalGradient(0f to surface.copy(alpha = .35f), .16f to surface.copy(alpha = 0f), .45f to surface.copy(alpha = 0f), 1f to surface))
  }
}

@Composable
private fun Address(frame: ConnectFrame, state: ConnectState, actions: ConnectActions) {
  val focus = LocalFocusManager.current
  val colors = MaterialTheme.colorScheme
  if (frame.expired) StepTitle(tr(S.connect_again), tr(S.connect_again_text))
  else StepTitle(tr(S.connect_welcome, "app" to frame.appName), tr(S.connect_welcome_text))
  Pending(frame)
  // There is nothing to show yet, so it says so and goes on by itself.
  Appearing(if (frame.offline) tr(S.connect_offline) to tr(S.connect_offline_text) else null) { (title, text) ->
    AnswerCard(Icons.CloudOff, colors.onSurfaceVariant, title, text, Modifier.padding(bottom = 12.dp).testTag("offline"))
  }
  val find = {
    focus.clearFocus()
    actions.find()
  }
  Field(
    state.address, actions::setAddress, tr(S.connect_server), Icons.Server, "address",
    placeholder = tr(S.login_form_endpoint_hint), type = KeyboardType.Uri, action = ImeAction.Go, onAction = find,
  )
  PlainHttp(state, actions, tr(S.connect_try_https)) {
    actions.dismiss()
    actions.setAddress("https://" + state.address.trim().removePrefix("http://"))
    actions.find()
  }
  Problem(state, actions)
  if (state.question !is Question.PlainHttp) MainButton(tr(S.next), find, Modifier.testTag("next"), state.busy == null, state.busy == Busy.Find)
  FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceBetween) {
    QuietButton(tr(S.connect_more), "more-options", onClick = actions::openSettings)
    QuietButton(tr(S.login_form_try_demo), "demo", enabled = state.busy == null && !frame.offline, onClick = actions::demo)
  }
  Text(
    "${tr(S.server_info_box_app_version)} ${frame.version}", Modifier.padding(start = 12.dp, top = 8.dp), color = colors.onSurfaceVariant,
    style = MaterialTheme.typography.bodySmall,
  )
}

@Composable
private fun Pending(frame: ConnectFrame) {
  frame.pending?.let { Text(tr(S.to_login), Modifier.padding(bottom = 12.dp).testTag("pending:$it"), style = MaterialTheme.typography.titleMedium) }
}

/** Asked where the answer is given: nothing covers the address it is about. */
@Composable
private fun PlainHttp(state: ConnectState, actions: ConnectActions, other: String, onOther: () -> Unit) {
  val view = remember { BringIntoViewRequester() }
  val focus = LocalFocusManager.current
  val asked = state.question is Question.PlainHttp
  // The keyboard would cover what is asked.
  LaunchedEffect(asked) {
    if (!asked) return@LaunchedEffect
    focus.clearFocus()
    delay(SETTLES)
    view.bringIntoView()
  }
  Appearing((state.question as? Question.PlainHttp)?.server, Modifier.bringIntoViewRequester(view)) { server ->
    AnswerCard(StatusIcons.LockOpen, MaterialTheme.colorScheme.caution, tr(S.connect_http_title), tr(S.connect_http_warning, "server" to server), Modifier.padding(bottom = 12.dp).testTag("plain-http")) {
      QuietButton(other, "other", onClick = onOther)
      FilledTonalButton({ actions.answer(true) }, Modifier.heightIn(min = 48.dp).testTag("confirm")) { Text(tr(S.connect_go_anyway), fontWeight = FontWeight.SemiBold) }
    }
  }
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
  step.oauth?.let { MainButton(it, actions::oauth, Modifier.testTag("oauth"), state.busy == null, state.busy == Busy.OAuth, icon = StatusIcons.Key) }
  if (step.password && step.oauth != null) Row(Modifier.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
    HorizontalDivider(Modifier.weight(1f))
    Text(tr(S.connect_or_password), Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    HorizontalDivider(Modifier.weight(1f))
  }
  if (step.password) {
    PasswordForm(state, step, actions)
  } else {
    PlainHttp(state, actions, tr(S.cancel), actions::dismiss)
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
  PlainHttp(state, actions, tr(S.cancel), actions::dismiss)
  Problem(state, actions)
  if (state.question !is Question.PlainHttp) {
    if (step.oauth != null) SecondButton(tr(S.login), submit, Modifier.testTag("login"), state.busy == null && problem == null, state.busy == Busy.Password)
    else MainButton(tr(S.login), submit, Modifier.testTag("login"), state.busy == null && problem == null, state.busy == Busy.Password)
  }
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
  MainButton(tr(S.change_password), submit, Modifier.testTag("change"), ready, state.busy == Busy.ChangePassword)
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
      else -> Text(
        text, place.fillMaxWidth().semantics {
          liveRegion = LiveRegionMode.Polite
          error(text)
        },
        color = colors.error, style = MaterialTheme.typography.bodyMedium,
      )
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
    Modifier.fillMaxWidth().testTag(tag).semantics {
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
    shape = RoundedCornerShape(20.dp),
    visualTransformation = transformation,
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = type, imeAction = action),
    keyboardActions = if (onAction == null) KeyboardActions.Default else KeyboardActions { onAction() },
    colors = TextFieldDefaults.colors(
      focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
      focusedContainerColor = colors.surfaceContainerHighest, unfocusedContainerColor = colors.surfaceContainerHigh, errorContainerColor = colors.errorContainer.copy(alpha = .5f),
    ),
  )
  Spacer(Modifier.height(10.dp))
}
