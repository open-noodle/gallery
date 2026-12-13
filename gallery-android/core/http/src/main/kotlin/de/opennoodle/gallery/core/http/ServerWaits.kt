package de.opennoodle.gallery.core.http

/**
 * How long a silent server is waited for, in milliseconds. The app waits at most 5 s before a screen in front knows it is offline, which is the default; what is
 * not about that, as a test on a machine with more to do than it can, waits longer.
 */
class ServerWaits(
  /** A request without an answer is doubted after this. */
  val patience: Long = Reachability.PATIENCE,
  /** And then the server is asked whether it is there. */
  val probe: Long = Reachability.PROBE_TIMEOUT,
  val doubtAgain: Long = Reachability.DOUBT_AGAIN,
  /** Each question of [Discovery]. */
  val discovery: Long = Discovery.LIMIT,
  /** Each question of signing in. */
  val signIn: Long = 30_000,
  /** Telling the server of the end of a session, which ends here whatever it says. */
  val signOut: Long = 7_000,
)
