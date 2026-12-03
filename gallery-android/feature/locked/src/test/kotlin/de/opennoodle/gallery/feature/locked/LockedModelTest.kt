package de.opennoodle.gallery.feature.locked

import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `pin_auth.page.dart`, `locked_guard.dart`, `pin_registration_form.dart`, `pin_verification_form.dart`. */
@OptIn(ExperimentalCoroutinesApi::class)
class LockedModelTest {
  private class World(test: TestScope, folder: FakeFolder, biometrics: FakeBiometrics, online: Boolean) {
    private val scope = kotlinx.coroutines.CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler))
    val locked = FakeLocked(scope, folder, biometrics, MutableStateFlow(online))
    val folder = locked.folder
    val biometrics = locked.biometrics
    val model = locked.model
    val messages = ArrayList<LockedMessage>()
    val view get() = model.state.value.view
    val pin get() = view as LockedView.Pin
    fun type(pin: String) = locked.type(pin)
    fun opens(pin: String = "123456") = type(pin).also { assertEquals(LockedView.Open, view) }

    init {
      scope.launch { model.messages.collect { messages += it } }
    }
  }

  private fun world(folder: FakeFolder = FakeFolder(), biometrics: FakeBiometrics = FakeBiometrics(), online: Boolean = true, block: suspend World.() -> Unit) =
    runTest { World(this, folder, biometrics, online).block() }

  private fun World.asks(step: PinStep, problem: PinProblem? = null) = assertEquals(LockedView.Pin(step, 0, problem, false), view)

  // The PIN

  @Test
  fun `a PIN is asked for, and the right one opens`() = world {
    assertEquals(LockedView.Checking, view)
    model.enter()
    asks(PinStep.Enter)
    type("123")
    assertEquals(3, pin.digits)
    model.erase()
    assertEquals(2, pin.digits)
    type("3456")
    assertEquals(LockedView.Open, view)
    assertEquals(listOf("facts", "open 123456"), folder.calls)
  }

  @Test
  fun `a wrong one is said to be, and begins anew, as often as it takes`() = world {
    model.enter()
    repeat(7) {
      type("000000")
      asks(PinStep.Enter, PinProblem.Wrong)
    }
    type("1")
    assertNull("typing takes the reproach away", pin.problem)
    type("23456")
    assertEquals(LockedView.Open, view)
  }

  @Test
  fun `while the server thinks, nothing is typed`() = world {
    model.enter()
    folder.waits = CompletableDeferred()
    type("123456")
    assertTrue(pin.busy)
    type("9")
    model.erase()
    assertEquals(6, pin.digits)
    model.useBiometrics()
    folder.waits!!.complete(Unit)
    assertEquals(LockedView.Open, view)
    assertEquals(0, biometrics.asked)
  }

  @Test
  fun `a server that says something else is not called a wrong PIN`() = world {
    model.enter()
    folder.error = AppError.Validation("Too many requests")
    type("123456")
    asks(PinStep.Enter, PinProblem.Failed)
    folder.error = AppError.Unreachable
    type("123456")
    asks(PinStep.Enter, PinProblem.Offline)
  }

  @Test
  fun `the first time a PIN is made, typed twice, and opens the folder`() = world(FakeFolder(pin = null)) {
    model.enter()
    asks(PinStep.New)
    type("654321")
    asks(PinStep.ConfirmNew)
    type("654321")
    assertEquals(LockedView.Open, view)
    assertEquals("654321", folder.pin)
    assertEquals(listOf(LockedMessage.PinMade), messages)
    assertEquals(true, model.state.value.facts!!.hasPin)
  }

  @Test
  fun `two that differ are begun anew`() = world(FakeFolder(pin = null)) {
    model.enter()
    type("654321")
    type("654322")
    asks(PinStep.New, PinProblem.NotTheSame)
    assertNull("nothing was sent", folder.pin)
    type("111111")
    type("111111")
    assertEquals("111111", folder.pin)
  }

  @Test
  fun `a PIN made elsewhere meanwhile is asked for`() = world(FakeFolder(pin = null)) {
    model.enter()
    type("654321")
    folder.pin = "123456"
    type("654321")
    asks(PinStep.Enter)
    opens()
  }

  @Test
  fun `one reset elsewhere meanwhile is made anew`() = world {
    model.enter()
    folder.pin = null
    type("123456")
    asks(PinStep.New)
    assertEquals(false, model.state.value.facts!!.hasPin)
  }

  // Without the server

  @Test
  fun `without the server it is closed, and nobody is asked for a PIN that leads nowhere`() = world(online = false) {
    model.enter()
    assertEquals(LockedView.Missing(AppError.Offline), view)
    assertEquals("it is not even asked", emptyList<String>(), folder.calls)
    locked.online.value = true
    asks(PinStep.Enter)
  }

  @Test
  fun `a server that goes while it is asked for, and comes back`() = world {
    model.enter()
    type("12")
    locked.online.value = false
    assertEquals(LockedView.Missing(AppError.Offline), view)
    locked.online.value = true
    asks(PinStep.Enter)
    opens()
  }

  @Test
  fun `what the server answers instead is said`() = world {
    for (error in listOf(AppError.Unsupported, AppError.Unreachable, AppError.Bug(null))) {
      folder.error = error
      model.retry()
      assertEquals(LockedView.Missing(error), view)
    }
    folder.error = null
    model.retry()
    asks(PinStep.Enter)
  }

  // Leaving, and being closed

  @Test
  fun `leaving closes it, and the next visit begins with the question`() = world {
    model.enter()
    opens()
    val photos = model.photos.value!!
    model.leave()
    assertFalse(folder.isOpen.value)
    assertTrue(locked.source.closed)
    assertNull(model.photos.value)
    assertEquals(LockedView.Checking, view)
    model.enter()
    asks(PinStep.Enter)
    assertTrue(photos !== model.photos.value)
  }

  @Test
  fun `a question that was left is not answered later`() = world {
    model.enter()
    folder.waits = CompletableDeferred()
    type("123456")
    model.leave()
    folder.waits!!.complete(Unit)
    assertEquals(LockedView.Checking, view)
  }

  @Test
  fun `closed by time, it asks again, and not by itself for a finger`() = world(biometrics = FakeBiometrics(BiometricsState.On)) {
    model.enter()
    assertEquals(1, biometrics.asked)
    opens()
    folder.isOpen.value = false
    asks(PinStep.Enter)
    assertNull(model.photos.value)
    assertEquals("whoever holds the phone now did not ask", 1, biometrics.asked)
  }

  @Test
  fun `out of sight what was typed is gone`() = world {
    model.enter()
    type("1234")
    model.hide()
    asks(PinStep.Enter)
    type("123456")
    assertEquals(LockedView.Open, view)
  }

  @Test
  fun `entering again, as when the window turns, changes nothing`() = world {
    model.enter()
    type("12")
    model.enter()
    assertEquals(2, pin.digits)
    type("3456")
    model.enter()
    assertEquals(LockedView.Open, view)
    assertEquals(1, folder.calls.count { it == "facts" })
  }

  // Biometrics

  @Test
  fun `a kept PIN is asked the fingers for at once, and opens`() = world(biometrics = FakeBiometrics(BiometricsState.On, "123456")) {
    model.enter()
    assertEquals(LockedView.Open, view)
    assertEquals(1, biometrics.asked)
  }

  @Test
  fun `declined, the keys are there, and the button asks again`() = world(biometrics = FakeBiometrics(BiometricsState.On)) {
    model.enter()
    asks(PinStep.Enter)
    biometrics.pin = "123456"
    model.useBiometrics()
    assertEquals(LockedView.Open, view)
    assertEquals(2, biometrics.asked)
  }

  @Test
  fun `other fingers than when it was kept take the PIN`() = world(biometrics = FakeBiometrics(BiometricsState.On).apply { reads = ReadPin.Changed }) {
    model.enter()
    asks(PinStep.Enter, PinProblem.BiometricsChanged)
    assertEquals(BiometricsState.Off, biometrics.state.value)
    assertEquals(listOf("facts"), folder.calls)
  }

  @Test
  fun `what else the phone says is said`() = world(biometrics = FakeBiometrics(BiometricsState.On)) {
    for ((read, problem) in mapOf(ReadPin.LockedOut to PinProblem.LockedOut, ReadPin.Failed to PinProblem.AuthenticationFailed)) {
      biometrics.reads = read
      model.retry()
      asks(PinStep.Enter, problem)
    }
  }

  @Test
  fun `a PIN changed elsewhere is forgotten, and no other answer forgets it`() = world(biometrics = FakeBiometrics(BiometricsState.On, "999999")) {
    folder.error = null
    model.enter()
    asks(PinStep.Enter, PinProblem.Wrong)
    assertEquals(1, biometrics.forgotten)
  }

  @Test
  fun `a server away or a limit is no reason to forget it`() = world(biometrics = FakeBiometrics(BiometricsState.On, "123456")) {
    model.enter()
    folder.isOpen.value = false
    for ((error, problem) in mapOf(AppError.Unreachable to PinProblem.Offline, AppError.Validation("Too many requests") to PinProblem.Failed)) {
      folder.error = error
      model.useBiometrics()
      asks(PinStep.Enter, problem)
    }
    assertEquals(0, biometrics.forgotten)
  }

  @Test
  fun `it is turned on with the PIN and a finger`() = world(biometrics = FakeBiometrics(BiometricsState.Off)) {
    model.enter()
    model.useBiometrics()
    asks(PinStep.EnterForBiometrics)
    type("000000")
    asks(PinStep.EnterForBiometrics, PinProblem.Wrong)
    assertEquals("not before the PIN is right", 0, biometrics.asked)
    type("123456")
    assertEquals(LockedView.Open, view)
    assertEquals("123456", biometrics.saved)
    assertEquals(listOf(LockedMessage.BiometricsOn), messages)
  }

  @Test
  fun `without the finger it is open all the same, and nothing is kept`() = world(biometrics = FakeBiometrics(BiometricsState.Off)) {
    model.enter()
    for ((saved, message) in mapOf(
      SavedPin.Cancelled to null, SavedPin.LockedOut to LockedMessage.BiometricsLockedOut, SavedPin.Unavailable to LockedMessage.BiometricsUnavailable,
      SavedPin.Failed to LockedMessage.BiometricsFailed,
    )) {
      messages.clear()
      biometrics.saves = saved
      if (view == LockedView.Open) model.turnBiometrics(true) else model.useBiometrics()
      opens()
      assertNull(biometrics.saved)
      assertEquals(listOfNotNull(message), messages)
    }
  }

  @Test
  fun `it is turned on and off from within too`() = world(biometrics = FakeBiometrics(BiometricsState.Off)) {
    model.enter()
    opens()
    model.turnBiometrics(true)
    asks(PinStep.EnterForBiometrics)
    opens()
    assertEquals(BiometricsState.On, biometrics.state.value)
    model.turnBiometrics(false)
    assertEquals(BiometricsState.Off, biometrics.state.value)
    assertEquals(LockedView.Open, view)
  }

  @Test
  fun `a phone without any offers none`() = world {
    model.enter()
    model.useBiometrics()
    asks(PinStep.Enter)
    assertEquals(0, biometrics.asked)
  }

  // Changing and resetting

  @Test
  fun `the PIN is changed with the one there is`() = world(biometrics = FakeBiometrics(BiometricsState.On)) {
    model.enter()
    opens()
    model.changePin()
    asks(PinStep.Current)
    type("123456")
    asks(PinStep.ChangeTo)
    type("222222")
    asks(PinStep.ConfirmChange)
    type("333333")
    asks(PinStep.ChangeTo, PinProblem.NotTheSame)
    type("222222")
    type("222222")
    assertEquals(LockedView.Open, view)
    assertEquals("222222", folder.pin)
    assertEquals("what was kept is the old one", BiometricsState.Off, biometrics.state.value)
    assertEquals(listOf(LockedMessage.PinChanged), messages)
  }

  @Test
  fun `a wrong one changes nothing`() = world {
    model.enter()
    opens()
    model.changePin()
    for (pin in listOf("000000", "222222", "222222")) type(pin)
    asks(PinStep.Current, PinProblem.Wrong)
    assertEquals("123456", folder.pin)
  }

  @Test
  fun `a forgotten one is reset with the password, and made anew`() = world(biometrics = FakeBiometrics(BiometricsState.On)) {
    model.enter()
    model.resetPin()
    assertEquals(LockedView.Reset(null, false), view)
    model.reset("")
    model.reset("wrong")
    assertEquals(LockedView.Reset(PinProblem.WrongPassword, false), view)
    model.reset("right")
    asks(PinStep.New)
    assertEquals(listOf(LockedMessage.PinReset), messages)
    assertEquals(1, biometrics.forgotten)
    assertEquals(listOf("reset wrong", "reset right"), folder.calls.filter { "reset" in it })
  }

  @Test
  fun `reset from within, the folder is closed`() = world {
    model.enter()
    opens()
    model.resetPin()
    model.reset("right")
    asks(PinStep.New)
    assertNull(model.photos.value)
  }

  @Test
  fun `back leads from each of them to where they began`() = world(biometrics = FakeBiometrics(BiometricsState.Off)) {
    model.enter()
    assertFalse("the page goes", model.canGoBack)
    for (into in listOf({ model.resetPin() }, { model.changePin() }, { model.useBiometrics() })) {
      into()
      assertTrue(model.canGoBack)
      model.back()
      asks(PinStep.Enter)
    }
    opens()
    assertFalse(model.canGoBack)
    model.changePin()
    type("123")
    model.back()
    assertEquals(LockedView.Open, view)
  }

  // Photos

  @Test
  fun `photos are unlocked, and can be put back`() = world {
    model.enter()
    opens()
    val photos = model.photos.value!!
    val messages = ArrayList<PhotosMessage>().also { list -> kotlinx.coroutines.CoroutineScope(UnconfinedTestDispatcher()).launch { photos.messages.collect { list += it } } }
    photos.selection.toggle(FakePhotos.snapshot(6), 1)
    photos.selection.toggle(FakePhotos.snapshot(6), 2)
    photos.unlock()
    val ids = listOf(RemoteId(1, 2), RemoteId(1, 3))
    assertEquals(listOf<Mutation>(Mutation.Unlock(ids)), locked.mutations.started)
    assertEquals(listOf<PhotosMessage>(PhotosMessage.Unlocked(2, Mutation.Lock(ids))), messages)
    assertTrue("what was done is no longer selected", photos.selection.state.value.isEmpty)
    assertEquals("the server is not locked before it is through", 1, folder.kept.size)
    photos.undo((messages.single() as PhotosMessage.Unlocked).undo!!)
    assertEquals(Mutation.Lock(ids), locked.mutations.started.last())
  }

  @Test
  fun `deleted is deleted for good, and what failed is still selected`() = world {
    model.enter()
    opens()
    val photos = model.photos.value!!
    photos.selection.toggle(FakePhotos.snapshot(6), 0)
    photos.selection.toggle(FakePhotos.snapshot(6), 1)
    assertEquals(2, photos.deletable)
    locked.mutations.fails = setOf(RemoteId(1, 1))
    photos.delete()
    assertEquals(listOf<Mutation>(Mutation.DeleteForever(listOf(RemoteId(1, 1), RemoteId(1, 2)))), locked.mutations.started)
    assertEquals(1, photos.selection.state.value.size)
    assertEquals("the server may have closed it", 1, folder.checks)
  }

  @Test
  fun `sharing and downloading are of what is selected`() = world {
    model.enter()
    opens()
    val photos = model.photos.value!!
    photos.selection.toggle(FakePhotos.snapshot(6), 3)
    locked.transfers.error = AppError.Unreachable
    photos.share()
    assertEquals("it can be tried again", 1, photos.selection.state.value.size)
    locked.transfers.error = null
    photos.share()
    assertTrue(photos.selection.state.value.isEmpty)
    assertEquals(listOf(listOf(RemoteId(1, 4)), listOf(RemoteId(1, 4))), locked.transfers.shared)
    photos.selection.toggle(FakePhotos.snapshot(6), 3)
    photos.download()
    assertEquals(listOf(listOf(RemoteId(1, 4))), locked.transfers.downloaded)
  }

  @Test
  fun `offline nothing that needs the server is done`() = world {
    model.enter()
    opens()
    val photos = model.photos.value!!
    photos.selection.toggle(FakePhotos.snapshot(6), 0)
    locked.context.value = actionContext(online = false)
    photos.unlock()
    photos.delete()
    photos.share()
    photos.download()
    assertEquals(0, locked.mutations.started.size + locked.transfers.shared.size + locked.transfers.downloaded.size)
  }
}
