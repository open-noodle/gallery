package de.opennoodle.gallery.core.backup

/** What runs without a screen. The first three upload until nothing is left; the others are how it begins. */
enum class RunKind {
  /** The regular job: it begins while the app is visible and holds the uploader when it is left. */
  Upload,

  /** "Back up now", where Android has jobs for what the user asked for (14 and later). */
  Transfer,

  /** The same before Android 14: a service that was started while the app is visible. */
  Service,

  /** Every few hours. */
  Periodic,

  /** Every hour on the charger. */
  Charging,

  /** A photo was taken. */
  NewPhotos,
}

enum class RunEnded {
  /** Nothing is left to do now. */
  Done,

  /** Something is in the way of all photos. */
  Blocked,

  /** Android stopped it. [RunEnd.detail] is its reason, where it gives one. */
  Stopped,

  /** The process ended under it. */
  Died,

  /** Nobody is signed in any more. */
  SignedOut,
  Failed,
}

data class RunEnd(val why: RunEnded, val detail: String? = null) {
  companion object {
    fun of(result: RunResult) = when (val stop = result.stop) {
      Stop.Done, Stop.Budget -> RunEnd(RunEnded.Done)
      is Stop.Blocked -> RunEnd(RunEnded.Blocked, stop.reason.name)
      Stop.SessionOver -> RunEnd(RunEnded.SignedOut)
    }
  }
}

/** One of them. [end] is null while it runs. [conditions] is what the phone was like when it began, in plain words for the log. */
data class BackgroundRun(
  val id: Long, val kind: RunKind, val beganAt: Long, val conditions: String, val endedAt: Long?, val end: RunEnd?, val uploaded: Int, val failed: Int,
) {
  /** It found nothing it could do, so doing the same again soon would not either. */
  val wasFruitless get() = end?.why == RunEnded.Blocked && uploaded == 0
}

enum class InterruptedBy {
  /** Force stop, or hibernation of an app that was not used for long: Android does not tell which. */
  ForceStop,

  /** The triggers were gone, and Android gives no reason. */
  Unknown,
}

/** Nothing could run between [at] and the next start of the app. */
data class Interruption(val at: Long, val by: InterruptedBy)

/** See the table. */
data class Watch(val armedAt: Long? = null, val lookedAt: Long = 0, val interruption: Interruption? = null)

/** Why a process of the app ended, as Android tells it. */
data class Exit(val at: Long, val why: ExitReason, val detail: String)

enum class ExitReason {
  /** "Stop" in the Task Manager: the process and what the user had asked for end, the triggers stay. */
  TaskManager,

  /** Everything ends, and nothing runs before the app is opened. */
  ForceStop,
  LowMemory, Crash, NotResponding,

  /** An update of the app, a permission taken away, and whatever else needs no words. */
  Other,
  ;

  companion object {
    private const val USER_REQUESTED = 10

    /** [reason] and [description] as in `ApplicationExitInfo`. */
    fun of(reason: Int, description: String): ExitReason = when (reason) {
      3 -> LowMemory
      4, 5, 7 -> Crash
      6 -> NotResponding
      USER_REQUESTED -> when {
        "STOP APP" in description.uppercase() -> TaskManager
        // Installing over it ends it the same way.
        description.contains("install", ignoreCase = true) || description.contains("update", ignoreCase = true) || description.contains("replace", ignoreCase = true) -> Other
        description.contains("force", ignoreCase = true) || description.startsWith("stop ") || description.startsWith("fully stop") || "from pid" in description -> ForceStop
        else -> Other
      }
      else -> Other
    }
  }
}

/**
 * Whether background backup was cut off, from what is left after it. [hasPersisted]: Android still has the triggers that
 * survive a reboot. They are gone only after a force stop, or its like.
 */
fun interruption(watch: Watch, hasPersisted: Boolean, exits: List<Exit>, lastRunAt: Long?): Interruption? {
  val armed = watch.armedAt ?: return null
  if (hasPersisted) return null
  val stop = exits.filter { it.why == ExitReason.ForceStop && it.at > watch.lookedAt }.maxByOrNull { it.at }
  val at = stop?.at ?: maxOf(armed, lastRunAt ?: 0)
  return Interruption(at, if (stop != null) InterruptedBy.ForceStop else InterruptedBy.Unknown)
}
