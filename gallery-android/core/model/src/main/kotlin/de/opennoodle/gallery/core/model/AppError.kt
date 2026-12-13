package de.opennoodle.gallery.core.model

/** Every failure a screen or a backup reason can name. */
sealed interface AppError {
  /** No network at all. */
  data object Offline : AppError

  /** There is a network, but the server does not answer, or answers with a server error. */
  data object Unreachable : AppError

  /** Android 17 and later: the server is on the local network and the user denied access to it. */
  data object LocalNetworkNotAllowed : AppError

  /** The server's address is a private plain http one, and the user has not approved this network yet. */
  data object UnverifiedNetwork : AppError

  data object Unauthorized : AppError

  data object Forbidden : AppError

  /** It existed and does not any more, or this user never could see it. */
  data object Gone : AppError

  /** The server is too old, or is stock Immich and this is a Gallery feature. */
  data object Unsupported : AppError

  data object Quota : AppError

  /** No room left on this phone. */
  data object DeviceFull : AppError

  /** The server rejected the request. [message] is the server's own wording, in its language. */
  data class Validation(val message: String?) : AppError

  /** Ours to fix. [cause] goes to the log, never to the screen. */
  data class Bug(val cause: Throwable?) : AppError
}

/** The server cannot be asked from here: no network, no answer, or a network that may not or not yet be used. */
val AppError.isServerAway: Boolean
  get() = this == AppError.Offline || this == AppError.Unreachable || this == AppError.LocalNetworkNotAllowed || this == AppError.UnverifiedNetwork

class AppException(val error: AppError, cause: Throwable? = (error as? AppError.Bug)?.cause) :
  Exception(error.toString(), cause)
