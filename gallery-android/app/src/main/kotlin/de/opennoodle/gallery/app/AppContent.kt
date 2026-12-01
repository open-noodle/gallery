package de.opennoodle.gallery.app

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.media.mediaPermissions
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.feature.connect.ConnectActions
import de.opennoodle.gallery.feature.connect.ConnectFrame
import de.opennoodle.gallery.feature.connect.ConnectModel
import de.opennoodle.gallery.feature.connect.ConnectScreen
import de.opennoodle.gallery.feature.connect.ConnectedScreen
import de.opennoodle.gallery.feature.connect.ConnectedState
import de.opennoodle.gallery.feature.connect.Step
import de.opennoodle.gallery.feature.settings.AdvancedActions
import de.opennoodle.gallery.feature.settings.AdvancedScreen
import de.opennoodle.gallery.feature.settings.AdvancedState
import de.opennoodle.gallery.feature.settings.CertificateMessage
import de.opennoodle.gallery.feature.settings.DeviceIndexScreen
import de.opennoodle.gallery.feature.settings.DeviceIndexState
import de.opennoodle.gallery.feature.settings.HeadersScreen
import de.opennoodle.gallery.feature.settings.LanguageScreen
import de.opennoodle.gallery.feature.settings.LogsScreen
import de.opennoodle.gallery.feature.settings.SettingsScreen
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The first screen, which the session decides, and the pages above it. The shell of slice 12 takes over from here. */
@Composable
fun AppContent(graph: AppGraph, model: MainViewModel, connect: ConnectModel, main: MainState, activity: Activity, modifier: Modifier = Modifier) {
  val core by produceState<AppCore?>(null) { value = graph.core.await() }
  val ready = core ?: return
  val states = rememberSaveableStateHolder()
  val open = remember { mutableSetOf<Route>() }
  LaunchedEffect(main.pages) {
    // A page that was left starts over.
    (open - main.pages.toSet()).forEach { states.removeState("$it") }
    open.clear()
    open += main.pages
  }
  Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
    val page = main.pages.lastOrNull()
    if (page == null) {
      if (main.session is SessionState.Active) Connected(graph, ready, model) else Connect(main, connect, model)
    } else {
      BackPage(page, model::pop) {
        states.SaveableStateProvider("$page") { Page(page, graph, ready, model, connect, activity) }
      }
    }
  }
}

@Composable
private fun Connect(main: MainState, connect: ConnectModel, model: MainViewModel) {
  val state by connect.state.collectAsStateWithLifecycle()
  BackHandler(state.step != Step.Address) { connect.back() }
  val actions = remember(connect, model) {
    object : ConnectActions {
      override fun setAddress(text: String) = connect.setAddress(text)
      override fun find() = connect.find()
      override fun setEmail(text: String) = connect.setEmail(text)
      override fun password(password: String) = connect.password(password)
      override fun oauth() = connect.oauth()
      override fun demo() = connect.demo()
      override fun retryOptions() = connect.retryOptions()
      override fun changePassword(current: String, new: String) = connect.changePassword(current, new)
      override fun answer(yes: Boolean) = connect.answer(yes)
      override fun dismiss() = connect.dismiss()
      override fun back() {
        connect.back()
      }
      override fun openSettings() = model.push(Route.Settings)
    }
  }
  val name = androidx.compose.ui.res.stringResource(R.string.app_name)
  ConnectScreen(ConnectFrame(name, BuildConfig.VERSION_NAME, main.pending, main.session is SessionState.Expired), state, actions)
}

@Composable
private fun Connected(graph: AppGraph, core: AppCore, model: MainViewModel) {
  val link by core.connection.link.collectAsStateWithLifecycle()
  val facts by core.facts.state.collectAsStateWithLifecycle()
  val name = androidx.compose.ui.res.stringResource(R.string.app_name)
  var approving by remember { mutableStateOf(false) }
  var signOutFailed by rememberSaveable { mutableStateOf(false) }
  ConnectedScreen(
    ConnectedState(name, core.sessions.secret?.user, link, facts, approving, signOutFailed),
    onSettings = { model.push(Route.Settings) },
    onApproveNetwork = {
      approving = true
      graph.scope.launch {
        val session = (core.sessions.state.value as? SessionState.Active)?.session
        val shown = link?.unverifiedNetwork
        if (session != null && shown != null) core.connection.approveNetwork(session, shown)
        approving = false
      }
    },
    onSignOut = { graph.scope.launch { signOutFailed = !core.signIn.signOut() } },
  )
}

@Composable
private fun Page(page: Route, graph: AppGraph, core: AppCore, model: MainViewModel, connect: ConnectModel, activity: Activity) {
  val scope = rememberCoroutineScope()
  val back = model::pop
  when (page) {
    Route.Settings -> SettingsScreen({ back() }, { model.push(it) })
    Route.LanguageSettings -> LanguageScreen(graph.strings.shipped, graph.language.current(), { graph.language.choose(it, activity) }, { back() })
    Route.AdvancedSettings -> Advanced(graph, core, model, connect, activity)
    is Route.HeaderSettings -> {
      val headers by core.settings.headers.collectAsStateWithLifecycle()
      HeadersScreen(page.origin, headers[page.origin].orEmpty(), { graph.scope.launch { core.settings.setHeaders(page.origin, it) }; back() }, { back() })
    }
    Route.Logs -> {
      var lines by remember { mutableStateOf<List<String>?>(null) }
      LaunchedEffect(Unit) { lines = core.appLog.read(LOG_LINES) }
      LogsScreen(
        lines,
        onShare = { scope.launch { share(core, activity) } },
        onClear = {
          scope.launch {
            core.appLog.clear()
            lines = core.appLog.read(LOG_LINES)
          }
        },
        onBack = { back() },
      )
    }
    Route.DeviceIndex -> Device(graph, core, model)
    // Destinations arrive with their slices.
    else -> LaunchedEffect(page) { back() }
  }
}

@Composable
private fun Advanced(graph: AppGraph, core: AppCore, model: MainViewModel, connect: ConnectModel, activity: Activity) {
  val level by core.appLog.level.collectAsStateWithLifecycle()
  val headers by core.settings.headers.collectAsStateWithLifecycle()
  val certificate by core.settings.certificate.collectAsStateWithLifecycle()
  var message by remember { mutableStateOf<CertificateMessage?>(null) }
  val link by core.connection.link.collectAsStateWithLifecycle()
  // What headers and certificate are for: the server in use, or the one about to be.
  val server = link?.address ?: connect.state.collectAsStateWithLifecycle().value.address
  val actions = remember(core) {
    object : AdvancedActions {
      override fun setLevel(level: LogLevel) {
        graph.scope.launch { core.appLog.setLevel(level) }
      }

      override fun originOf(address: String) = core.settings.originOf(address)

      override fun openHeaders(origin: String) = model.push(Route.HeaderSettings(origin))

      override fun importCertificate(origin: String, file: android.net.Uri, password: String) {
        graph.scope.launch {
          val bytes = withContext(Dispatchers.IO) {
            try {
              activity.contentResolver.openInputStream(file)?.use { it.readAtMost(MAX_CERTIFICATE) }
            } catch (_: IOException) {
              null
            }
          }
          val imported = bytes != null && core.settings.importCertificate(origin, bytes, password)
          message = if (imported) CertificateMessage.Imported else CertificateMessage.Invalid
        }
      }

      override fun useInstalledCertificate(origin: String, alias: String) {
        graph.scope.launch { core.settings.useInstalledCertificate(origin, alias) }
      }

      override fun removeCertificate() {
        graph.scope.launch {
          core.settings.removeCertificate()
          message = CertificateMessage.Removed
        }
      }
    }
  }
  AdvancedScreen(AdvancedState(level, server, headers, certificate, message), actions, { model.pop() })
}

@Composable
private fun Device(graph: AppGraph, core: AppCore, model: MainViewModel) {
  val device by produceState<DeviceCatalogPort?>(null) { value = core.device.await() }
  val state by produceState<DeviceIndexState?>(null, device) {
    val port = device ?: return@produceState
    val account = (core.sessions.state.value as? SessionState.Active)?.session?.account
    combine(port.index, port.hashing, port.albums(account), ::DeviceIndexState).collect { value = it }
  }
  DeviceIndexScreen(
    state, mediaPermissions(),
    onRefresh = { graph.scope.launch { device?.refresh() } },
    onRetry = { graph.scope.launch { device?.retryFailed() } },
    onBack = { model.pop() },
  )
}

private fun InputStream.readAtMost(limit: Int): ByteArray {
  val buffer = ByteArray(limit)
  var size = 0
  while (size < limit) {
    val count = read(buffer, size, limit - size)
    if (count < 0) break
    size += count
  }
  return buffer.copyOf(size)
}

private suspend fun share(core: AppCore, activity: Activity) {
  val file = activity.cacheDir.resolve("shared/gallery-log.txt")
  withContext(Dispatchers.IO) {
    file.parentFile?.mkdirs()
    file.outputStream().use { core.appLog.export(it) }
  }
  val uri = FileProvider.getUriForFile(activity, "${BuildConfig.APPLICATION_ID}.files", file)
  val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
  send.clipData = ClipData.newRawUri(null, uri)
  activity.startActivity(Intent.createChooser(send, null))
}

/** A page that follows the back gesture and leaves with it. */
@Composable
private fun BackPage(page: Route, onBack: () -> Unit, content: @Composable () -> Unit) {
  val policy = LocalMotionPolicy.current
  val progress = remember(page) { Animatable(0f) }
  PredictiveBackHandler { events ->
    try {
      events.collect { if (!policy.reduced) progress.snapTo(it.progress) }
      onBack()
    } catch (e: CancellationException) {
      progress.animateTo(0f, policy.movement(Spring.Recoil))
      throw e
    }
  }
  Box(
    Modifier.fillMaxSize().graphicsLayer {
      val scale = 1f - BACK_SHRINK * progress.value
      scaleX = scale
      scaleY = scale
    },
  ) { content() }
}

private const val BACK_SHRINK = .1f
private const val LOG_LINES = 2_000
private const val MAX_CERTIFICATE = 1_000_000
