package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A screen that can show photos, found on this network. [id] is the same for it in every search. */
data class CastReceiver(val id: String, val name: String)

/** How far a connection to a receiver is. */
enum class CastPhase { Idle, Connecting, Connected }

/** What the receiver does with a video, as it says (`cast_manager_state.dart`). */
enum class CastPlayer { Idle, Buffering, Playing, Paused }

/**
 * Casting, as it is now. [receiver] is the one connected or being connected to; [showing] the photo on it. [error] is what went wrong
 * last, until the next attempt.
 */
data class CastState(
  val phase: CastPhase = CastPhase.Idle,
  val receiver: CastReceiver? = null,
  val showing: RemoteId? = null,
  val player: CastPlayer = CastPlayer.Idle,
  val positionMs: Long = 0,
  val durationMs: Long = 0,
  val error: AppError? = null,
) {
  val isConnected: Boolean get() = phase == CastPhase.Connected
}

/** What became of a photo sent to the receiver. */
sealed interface CastShown {
  data object Shown : CastShown

  /** It is already there. */
  data object Same : CastShown

  /** Only this phone has it, which the receiver cannot reach: what was shown is taken away (appendix A, 37). */
  data object DeviceOnly : CastShown

  data object NotConnected : CastShown

  data class Failed(val error: AppError) : CastShown
}

/**
 * Photos and videos on a television, as the Flutter app casts them: Google Cast's default receiver, which fetches each from the
 * server by itself. Builds without it have [None], whose [isAvailable] hides every way in. Calls are made from the main thread.
 */
interface Casting {
  /** This build can cast. */
  val isAvailable: Boolean

  val state: StateFlow<CastState>

  /** The receivers that answer within a few seconds. A failed search is an [de.opennoodle.gallery.core.model.AppException]. */
  suspend fun discover(): List<CastReceiver>

  /** Ends any other connection first. Null when it is connected. */
  suspend fun connect(receiver: CastReceiver): AppError?

  /** Sends [photo] unless it is the one shown, or [again]. */
  suspend fun show(photo: AssetDetails, again: Boolean = false): CastShown

  /** Of a video on the receiver. */
  fun play(on: Boolean)

  fun seek(toMs: Long)

  /** Takes the photo off the receiver and stays connected. */
  fun stop()

  suspend fun disconnect()

  object None : Casting {
    override val isAvailable = false
    override val state: StateFlow<CastState> = MutableStateFlow(CastState())
    override suspend fun discover(): List<CastReceiver> = emptyList()
    override suspend fun connect(receiver: CastReceiver): AppError = AppError.Unsupported
    override suspend fun show(photo: AssetDetails, again: Boolean): CastShown = CastShown.NotConnected
    override fun play(on: Boolean) = Unit
    override fun seek(toMs: Long) = Unit
    override fun stop() = Unit
    override suspend fun disconnect() = Unit
  }
}
