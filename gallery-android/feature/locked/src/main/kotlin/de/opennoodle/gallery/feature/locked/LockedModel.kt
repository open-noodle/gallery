package de.opennoodle.gallery.feature.locked

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.rest.locked.LockedFolder
import de.opennoodle.gallery.core.rest.locked.PIN_LENGTH
import de.opennoodle.gallery.core.rest.locked.PinAnswer
import de.opennoodle.gallery.core.rest.locked.PinFacts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the keys are for. */
enum class PinStep {
  Enter,

  /** The same, and then it is kept for the next time. */
  EnterForBiometrics,
  New, ConfirmNew, Current, ChangeTo, ConfirmChange,
}

enum class PinProblem { Wrong, WrongPassword, NotTheSame, BiometricsChanged, LockedOut, AuthenticationFailed, Offline, Failed }

enum class LockedMessage { PinMade, PinChanged, PinReset, BiometricsOn, BiometricsFailed, BiometricsLockedOut, BiometricsUnavailable }

sealed interface LockedView {
  data object Checking : LockedView

  /** The server has not said anything, so there is nothing to ask for. */
  data class Missing(val error: AppError) : LockedView

  /** [hint]: of the PIN that was typed, how many digits there are; never which. */
  data class Pin(val step: PinStep, val digits: Int, val problem: PinProblem?, val busy: Boolean) : LockedView

  data class Reset(val problem: PinProblem?, val busy: Boolean) : LockedView

  data object Open : LockedView
}

data class LockedState(
  val view: LockedView = LockedView.Checking,
  /** Null until the server said. */
  val facts: PinFacts? = null,
)

/**
 * The folder's page, and the question before it. Lives longer than one shape of the screen; what is typed lives here alone and in no
 * saved state, so a process that died begins again with the question.
 */
class LockedModel(
  private val scope: CoroutineScope,
  private val folder: LockedFolder,
  private val biometrics: Biometrics,
  private val isOnline: StateFlow<Boolean>,
  /** What is in it, made anew each time it opens and closed with it. */
  private val openPhotos: () -> LockedPhotos?,
) {
  private val current = MutableStateFlow(LockedState())
  val state: StateFlow<LockedState> = current.asStateFlow()
  private val said = MutableSharedFlow<LockedMessage>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  val messages: Flow<LockedMessage> = said
  val biometricsState: StateFlow<BiometricsState> get() = biometrics.state

  private val typed = StringBuilder()

  /** The first of two, or the one there is. */
  private var before = ""
  private var fresh = ""
  private var isHere = false
  private var asking: Job? = null

  private val inside = MutableStateFlow<LockedPhotos?>(null)

  /** Null while it is closed. */
  val photos: StateFlow<LockedPhotos?> = inside.asStateFlow()

  init {
    scope.launch {
      folder.isOpen.collect { open ->
        inside.value?.close()
        inside.value = if (open) openPhotos() else null
        if (open) return@collect show(LockedView.Open)
        if (current.value.view == LockedView.Open) if (isHere) start(prompt = false) else clear()
      }
    }
    scope.launch {
      isOnline.drop(1).distinctUntilChanged().collect { online ->
        val view = current.value.view
        when {
          !isHere -> Unit
          online -> if (view is LockedView.Missing) start(prompt = true)
          // Nothing that is typed now leads anywhere (4.12).
          view is LockedView.Pin && !view.busy || view is LockedView.Reset && !view.busy -> {
            forgetTyped()
            show(LockedView.Missing(AppError.Offline))
          }
        }
      }
    }
  }

  /** The page is there, anew or again. */
  fun enter() {
    if (isHere) return
    isHere = true
    if (folder.isOpen.value) show(LockedView.Open) else start(prompt = true)
  }

  /** The page is gone, or nobody sees it any more. */
  fun leave() {
    isHere = false
    folder.close()
    clear()
  }

  fun touched() = folder.touched()

  /** A picture could not be had. */
  fun check() = folder.check()

  /** Out of sight: what was typed is. */
  fun hide() {
    if (current.value.view is LockedView.Pin) type { it.setLength(0) }
  }

  fun retry() = start(prompt = true)

  private fun clear() {
    asking?.cancel()
    forgetTyped()
    current.value = LockedState()
  }

  private fun forgetTyped() {
    typed.setLength(0)
    before = ""
    fresh = ""
  }

  private fun start(prompt: Boolean) {
    asking?.cancel()
    forgetTyped()
    current.value = LockedState()
    asking = scope.launch {
      if (!isOnline.value) return@launch show(LockedView.Missing(AppError.Offline))
      val facts = try {
        folder.facts()
      } catch (e: AppException) {
        return@launch show(LockedView.Missing(e.error))
      }
      biometrics.refresh()
      current.update { it.copy(facts = facts) }
      if (!facts.hasPin) {
        // Whatever was kept is of a PIN that is no more.
        biometrics.forget()
        return@launch step(PinStep.New)
      }
      step(PinStep.Enter)
      if (prompt && biometrics.state.value == BiometricsState.On) authenticate()
    }
  }

  private fun show(view: LockedView) = current.update { it.copy(view = view) }

  private fun step(step: PinStep, problem: PinProblem? = null) {
    typed.setLength(0)
    show(LockedView.Pin(step, 0, problem, busy = false))
  }

  private fun type(change: (StringBuilder) -> Unit) {
    val pin = current.value.view as? LockedView.Pin ?: return
    if (pin.busy) return
    change(typed)
    show(pin.copy(digits = typed.length, problem = if (typed.isEmpty()) pin.problem else null))
  }

  fun digit(digit: Char) {
    if (typed.length >= PIN_LENGTH) return
    type { it.append(digit) }
    if (typed.length == PIN_LENGTH) submit()
  }

  fun erase() = type { if (it.isNotEmpty()) it.setLength(it.length - 1) }

  private fun submit() {
    val pin = current.value.view as? LockedView.Pin ?: return
    val entered = typed.toString()
    when (pin.step) {
      PinStep.Enter, PinStep.EnterForBiometrics -> ask(pin) { open(pin.step, entered) }
      PinStep.New -> {
        fresh = entered
        step(PinStep.ConfirmNew)
      }
      PinStep.ConfirmNew -> if (entered == fresh) ask(pin) { create(entered) } else again(PinStep.New)
      PinStep.Current -> {
        before = entered
        step(PinStep.ChangeTo)
      }
      PinStep.ChangeTo -> {
        fresh = entered
        step(PinStep.ConfirmChange)
      }
      PinStep.ConfirmChange -> if (entered == fresh) ask(pin) { change(before, entered) } else again(PinStep.ChangeTo)
    }
  }

  private fun again(step: PinStep) {
    fresh = ""
    step(step, PinProblem.NotTheSame)
  }

  private fun ask(pin: LockedView.Pin, work: suspend () -> Unit) {
    show(pin.copy(digits = typed.length, problem = null, busy = true))
    asking = scope.launch { work() }
  }

  private suspend fun open(step: PinStep, pin: String) {
    when (val answer = folder.open(pin)) {
      PinAnswer.Done -> {
        if (step == PinStep.EnterForBiometrics) when (biometrics.save(pin)) {
          SavedPin.Done -> say(LockedMessage.BiometricsOn)
          SavedPin.Cancelled -> Unit
          SavedPin.LockedOut -> say(LockedMessage.BiometricsLockedOut)
          SavedPin.Unavailable -> say(LockedMessage.BiometricsUnavailable)
          SavedPin.Failed -> say(LockedMessage.BiometricsFailed)
        }
        // It may have been closed meanwhile.
        home()
      }
      PinAnswer.Wrong -> step(step, PinProblem.Wrong)
      PinAnswer.NoPin -> none()
      PinAnswer.HasPin -> step(step, PinProblem.Failed)
      is PinAnswer.Failed -> step(step, problemOf(answer.error))
    }
  }

  private suspend fun create(pin: String) {
    when (val answer = folder.create(pin)) {
      PinAnswer.Done -> {
        say(LockedMessage.PinMade)
        knows(hasPin = true)
        // It was typed twice just now.
        folder.open(pin)
        home()
      }
      // Made on another device meanwhile.
      PinAnswer.HasPin -> {
        knows(hasPin = true)
        step(PinStep.Enter)
      }
      is PinAnswer.Failed -> again(PinStep.New, problemOf(answer.error))
      PinAnswer.Wrong, PinAnswer.NoPin -> again(PinStep.New, PinProblem.Failed)
    }
  }

  private fun again(step: PinStep, problem: PinProblem) {
    fresh = ""
    step(step, problem)
  }

  private suspend fun change(pin: String, to: String) {
    when (val answer = folder.change(pin, to)) {
      PinAnswer.Done -> {
        // What is kept is the old one.
        biometrics.forget()
        say(LockedMessage.PinChanged)
        home()
      }
      PinAnswer.Wrong -> {
        forgetTyped()
        step(PinStep.Current, PinProblem.Wrong)
      }
      PinAnswer.NoPin -> none()
      PinAnswer.HasPin -> again(PinStep.ChangeTo, PinProblem.Failed)
      is PinAnswer.Failed -> again(PinStep.ChangeTo, problemOf(answer.error))
    }
  }

  private suspend fun none() {
    biometrics.forget()
    knows(hasPin = false)
    forgetTyped()
    step(PinStep.New)
  }

  private fun knows(hasPin: Boolean) = current.update { it.copy(facts = it.facts?.copy(hasPin = hasPin)) }

  private fun say(message: LockedMessage) {
    said.tryEmit(message)
  }

  private fun problemOf(error: AppError) = if (error.isServerAway) PinProblem.Offline else PinProblem.Failed

  private fun home() {
    forgetTyped()
    if (folder.isOpen.value) show(LockedView.Open) else step(PinStep.Enter)
  }

  // Biometrics

  fun useBiometrics() {
    val pin = current.value.view as? LockedView.Pin ?: return
    if (pin.busy || pin.step != PinStep.Enter) return
    when (biometrics.state.value) {
      BiometricsState.On -> {
        asking?.cancel()
        asking = scope.launch { authenticate() }
      }
      BiometricsState.Off -> step(PinStep.EnterForBiometrics)
      BiometricsState.None -> Unit
    }
  }

  /** From within the folder. */
  fun turnBiometrics(on: Boolean) {
    if (!on) scope.launch { biometrics.forget() } else if (biometrics.state.value == BiometricsState.Off) step(PinStep.EnterForBiometrics)
  }

  private suspend fun authenticate() {
    val pin = when (val read = biometrics.read()) {
      is ReadPin.Pin -> read.pin
      // The keys are there.
      ReadPin.Cancelled -> return
      ReadPin.Changed -> return step(PinStep.Enter, PinProblem.BiometricsChanged)
      ReadPin.LockedOut -> return step(PinStep.Enter, PinProblem.LockedOut)
      ReadPin.Failed -> return step(PinStep.Enter, PinProblem.AuthenticationFailed)
    }
    val view = current.value.view as? LockedView.Pin ?: return
    show(view.copy(digits = 0, problem = null, busy = true))
    when (val answer = folder.open(pin)) {
      PinAnswer.Done -> home()
      // It was changed elsewhere.
      PinAnswer.Wrong -> {
        biometrics.forget()
        step(PinStep.Enter, PinProblem.Wrong)
      }
      PinAnswer.NoPin -> none()
      PinAnswer.HasPin -> step(PinStep.Enter, PinProblem.Failed)
      is PinAnswer.Failed -> step(PinStep.Enter, problemOf(answer.error))
    }
  }

  // Managing the PIN

  fun changePin() {
    forgetTyped()
    step(PinStep.Current)
  }

  fun resetPin() {
    forgetTyped()
    show(LockedView.Reset(null, busy = false))
  }

  fun reset(password: String) {
    val view = current.value.view as? LockedView.Reset ?: return
    if (view.busy || password.isEmpty()) return
    show(LockedView.Reset(null, busy = true))
    asking = scope.launch {
      when (val answer = folder.reset(password)) {
        PinAnswer.Done, PinAnswer.NoPin -> {
          none()
          say(LockedMessage.PinReset)
        }
        PinAnswer.Wrong -> show(LockedView.Reset(PinProblem.WrongPassword, busy = false))
        PinAnswer.HasPin -> show(LockedView.Reset(PinProblem.Failed, busy = false))
        is PinAnswer.Failed -> show(LockedView.Reset(problemOf(answer.error), busy = false))
      }
    }
  }

  /** Whether there is a step back within the page; the page goes when there is none. */
  val canGoBack: Boolean get() = canGoBack(current.value.view)

  fun back() {
    if (canGoBack) {
      asking?.cancel()
      home()
    }
  }

  companion object {
    fun canGoBack(view: LockedView): Boolean = when (view) {
      is LockedView.Pin -> view.step != PinStep.Enter && view.step != PinStep.New && view.step != PinStep.ConfirmNew
      is LockedView.Reset -> true
      else -> false
    }
  }
}

internal val AppError.isServerAway: Boolean
  get() = this == AppError.Offline || this == AppError.Unreachable || this == AppError.LocalNetworkNotAllowed || this == AppError.UnverifiedNetwork
