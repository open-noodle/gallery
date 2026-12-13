package de.opennoodle.gallery.feature.locked

import kotlinx.coroutines.flow.StateFlow

enum class BiometricsState {
  /** This phone has none that a key can be tied to, or nobody has set them up. */
  None, Off, On,
}

enum class SavedPin { Done, Cancelled, LockedOut, Unavailable, Failed }

sealed interface ReadPin {
  class Pin(val pin: String) : ReadPin
  data object Cancelled : ReadPin

  /** Somebody was enrolled, or everybody removed, since: the key is gone, and with it the PIN. */
  data object Changed : ReadPin
  data object LockedOut : ReadPin
  data object Failed : ReadPin
}

/** The PIN, kept under a key that only the fingers and faces enrolled when it was kept can use. Asking shows the system's question. */
interface Biometrics {
  val state: StateFlow<BiometricsState>

  /** The phone's settings may have changed meanwhile. */
  fun refresh()

  suspend fun save(pin: String): SavedPin
  suspend fun read(): ReadPin
  suspend fun forget()
}
