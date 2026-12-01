package de.opennoodle.gallery.feature.connect

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.VersionMismatch
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.components.Problem as ProblemText

/** [pending] is where a link wanted to go before there was a session; [expired] when the server ended the last one. */
data class ConnectFrame(val appName: String, val version: String, val pending: Route? = null, val expired: Boolean = false)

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

@Composable
fun ConnectScreen(frame: ConnectFrame, state: ConnectState, actions: ConnectActions, modifier: Modifier = Modifier) {
  when (val step = state.step) {
    Step.Address -> FormPage(modifier) { Address(frame, state, actions) }
    is Step.Login -> FormPage(modifier, "", actions::back) { Login(frame, state, step, actions) }
    is Step.ChangePassword -> FormPage(modifier, tr(S.change_password), actions::back) { ChangePassword(state, step, actions) }
  }
  when (val question = state.question) {
    is Question.PlainHttp -> Confirm(
      tr(S.connect_http_title), tr(S.connect_http_warning, "server" to question.server), tr(S.`continue`),
      { actions.answer(true) }, actions::dismiss,
    )
    is Question.Redirect -> Confirm(
      tr(S.warning), tr(S.connect_redirect, "from" to question.from, "to" to question.to), tr(S.`continue`),
      { actions.answer(true) }, actions::dismiss,
    )
    is Question.SameServer -> Confirm(
      tr(S.connect_same_server), tr(S.connect_same_server_text, "user" to question.user, "address" to question.address),
      tr(S.connect_same_server_yes), { actions.answer(true) }, actions::dismiss,
      tr(S.connect_same_server_no), { actions.answer(false) },
    )
    null -> Unit
  }
}

@Composable
private fun ColumnScope.Title(frame: ConnectFrame) {
  Text(
    frame.appName,
    Modifier.padding(top = 32.dp, bottom = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.displaySmall,
  )
  frame.pending?.let { Text(tr(S.to_login), Modifier.testTag("pending:$it"), style = MaterialTheme.typography.titleMedium) }
  if (frame.expired) Notice(tr(S.connect_session_expired))
}

@Composable
private fun ColumnScope.Address(frame: ConnectFrame, state: ConnectState, actions: ConnectActions) {
  Title(frame)
  Field(
    state.address, actions::setAddress, tr(S.login_form_endpoint_url), "address",
    placeholder = tr(S.login_form_endpoint_hint), leftToRight = true, type = KeyboardType.Uri, action = ImeAction.Go, onAction = actions::find,
  )
  Problem(state.problem)
  MainButton(tr(S.next), actions::find, Modifier.testTag("next"), state.busy == null, state.busy == Busy.Find)
  Quiet(tr(S.login_form_try_demo), "demo", state.busy == null, actions::demo)
  Quiet(tr(S.settings), "settings", true, actions::openSettings)
  Text(
    "${tr(S.server_info_box_app_version)} ${frame.version}",
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

@Composable
private fun ColumnScope.Login(frame: ConnectFrame, state: ConnectState, step: Step.Login, actions: ConnectActions) {
  Title(frame)
  Text(step.address, style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Ltr))
  when (step.mismatch) {
    VersionMismatch.AppTooOld -> Notice(tr(S.connect_app_too_old))
    VersionMismatch.ServerTooOld -> Notice(tr(S.connect_server_too_old))
    null -> Unit
  }
  if (state.passwordChanged) Notice(tr(S.login_password_changed_success), warning = false)
  step.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
  if (step.unknown) {
    Notice(tr(S.connect_sign_in_options_unknown))
    Quiet(tr(S.retry), "retry", state.busy == null, actions::retryOptions)
  }
  if (step.password) {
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
      state.email, actions::setEmail, tr(S.email), "email", placeholder = tr(S.login_form_email_hint), problem = problem,
      leftToRight = true, type = KeyboardType.Email, content = ContentType.EmailAddress + ContentType.Username,
    )
    Password(password, { password = it }, tr(S.password), "password", ContentType.Password, ImeAction.Go, submit)
    Problem(state.problem)
    MainButton(tr(S.login), submit, Modifier.testTag("login"), state.busy == null && problem == null, state.busy == Busy.Password)
  } else {
    Problem(state.problem)
  }
  step.oauth?.let { text ->
    if (step.password) HorizontalDivider(Modifier.padding(vertical = 8.dp))
    if (step.password) {
      OutlinedButton(actions::oauth, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("oauth"), enabled = state.busy == null) { Text(text) }
    } else {
      MainButton(text, actions::oauth, Modifier.testTag("oauth"), state.busy == null, state.busy == Busy.OAuth)
    }
  }
  if (!step.password && step.oauth == null) {
    Text(tr(S.login_disabled), Modifier.testTag("disabled"), style = MaterialTheme.typography.bodyLarge)
  }
}

@Composable
private fun ColumnScope.ChangePassword(state: ConnectState, step: Step.ChangePassword, actions: ConnectActions) {
  var current by remember { mutableStateOf("") }
  var new by remember { mutableStateOf("") }
  var again by remember { mutableStateOf("") }
  val mismatch = if (again.isNotEmpty() && again != new) tr(S.change_password_form_password_mismatch) else null
  Text(tr(S.change_password_form_description, "name" to step.name), style = MaterialTheme.typography.bodyLarge)
  Password(current, { current = it }, tr(S.password), "current", ContentType.Password)
  Password(new, { new = it }, tr(S.change_password_form_new_password), "new", ContentType.NewPassword)
  val ready = state.busy == null && new.isNotEmpty() && again == new
  val submit = { if (ready) actions.changePassword(current, new) }
  Password(again, { again = it }, tr(S.change_password_form_confirm_password), "again", ContentType.NewPassword, ImeAction.Go, submit, mismatch)
  Problem(state.problem)
  MainButton(tr(S.change_password), submit, Modifier.testTag("change"), ready, state.busy == Busy.ChangePassword)
}

@Composable
private fun Problem(problem: Problem?) {
  if (problem == null) return
  ProblemText(
    when (problem) {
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
    },
  )
}

@Composable
private fun Quiet(text: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
  TextButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag), enabled = enabled) { Text(text) }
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
    value, onChange, label, tag, problem = problem, type = KeyboardType.Password, action = action, onAction = onAction, content = content,
    leftToRight = true, transformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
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
  tag: String,
  placeholder: String? = null,
  problem: String? = null,
  leftToRight: Boolean = false,
  type: KeyboardType = KeyboardType.Text,
  action: ImeAction = ImeAction.Next,
  onAction: (() -> Unit)? = null,
  content: ContentType? = null,
  transformation: VisualTransformation = VisualTransformation.None,
  trailing: (@Composable () -> Unit)? = null,
) {
  // Addresses, names and passwords are left to right in every language.
  val style = MaterialTheme.typography.bodyLarge.let { if (leftToRight) it.copy(textDirection = TextDirection.Ltr) else it }
  OutlinedTextField(
    value, onChange,
    Modifier.fillMaxWidth().testTag(tag).semantics {
      content?.let { contentType = it }
      problem?.let { error(it) }
    },
    label = { Text(label) },
    placeholder = placeholder?.let { { Text(it) } },
    supportingText = problem?.let { { Text(it) } },
    isError = problem != null,
    trailingIcon = trailing,
    textStyle = style,
    singleLine = true,
    visualTransformation = transformation,
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = type, imeAction = action),
    keyboardActions = if (onAction == null) KeyboardActions.Default else KeyboardActions { onAction() },
  )
}
