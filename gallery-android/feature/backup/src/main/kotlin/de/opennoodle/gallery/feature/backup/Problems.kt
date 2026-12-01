package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.backup.GlobalReason

/** Android's estimate of how much the app is used, which decides how often it may run. */
enum class StandbyBucket { Active, WorkingSet, Frequent, Rare, Restricted, Unknown }

/** What Android says about the app. Read whenever a screen returns to the front: settings change behind its back. */
data class SystemFacts(
  /** By the user, in Android's battery settings. */
  val backgroundRestricted: Boolean = false,
  /** Android may stop background work to save battery, as for every app nobody exempted. */
  val batteryOptimized: Boolean = true,
  val bucket: StandbyBucket = StandbyBucket.Unknown,
  /** Stops the app and takes its permissions when it is not used for months. */
  val hibernates: Boolean = false,
  val notifications: Boolean = true,
  /** Those that tell when backup has stopped. */
  val problemNotices: Boolean = true,
)

/** Gets in the way, or will. Each has a card with its own words and its own button. */
enum class Problem(val bad: Boolean, val fix: Fix) {
  SignedOut(true, Fix.SignIn),
  NoPhotos(true, Fix.Photos),
  Location(true, Fix.Location),
  StorageFull(true, Fix.StorageSettings),
  LocalNetwork(true, Fix.AppSettings),
  NewNetwork(false, Fix.ApproveNetwork),
  WrongServer(true, Fix.None),
  Server(true, Fix.TryNow),
  UpdateApp(true, Fix.Update),
  Quota(true, Fix.ServerStorage),
  OnlyPicked(true, Fix.Photos),

  /** Part of the server's data cannot be read. It decides nothing about backup. */
  HeldPart(false, Fix.Update),
  Index(false, Fix.TryNow),
  CardOut(false, Fix.None),

  /** Backup could not run before this start of the app. */
  Interrupted(false, Fix.Understood),
  Battery(false, Fix.AppSettings),
  Standby(false, Fix.BatterySettings),
  Hibernation(false, Fix.HibernationSettings),
  Notifications(false, Fix.Notifications),
}

/** What its button does. */
enum class Fix {
  None, SignIn,

  /** Asks Android, or opens the app's settings where it will not be asked any more. */
  Photos, Location, Notifications,
  AppSettings, BatterySettings, HibernationSettings, StorageSettings, ApproveNetwork, TryNow, Update, ServerStorage, Understood,
}

/** The one the sentence is about first, then what Android does, then what may come. */
fun problems(s: Situation, system: SystemFacts): List<Problem> {
  val status = s.status ?: return emptyList()
  val case = say(s).case
  if (case in setOf(Case.Loading, Case.NotSetUp)) return emptyList()
  val link = s.link
  return buildList {
    val reason = status.reason
    if (reason == GlobalReason.SignedOut || reason == GlobalReason.SignedOutByServer) {
      add(Problem.SignedOut)
      return@buildList
    }
    if (reason == GlobalReason.NoPhotoAccess) add(Problem.NoPhotos)
    if (reason == GlobalReason.NeedsLocation) add(Problem.Location)
    if (reason == GlobalReason.DeviceFull) add(Problem.StorageFull)
    if (reason == GlobalReason.LocalNetworkNotAllowed) add(Problem.LocalNetwork)
    if (reason == GlobalReason.NetworkNotApproved) add(Problem.NewNetwork)
    if (reason == GlobalReason.NotThisServer) add(Problem.WrongServer)
    // Without any network there is nothing to tell about the server.
    if (reason == GlobalReason.ServerUnreachable && link?.offline != true && case == Case.AwaySince) add(Problem.Server)
    if (reason == GlobalReason.CannotReadServer) add(Problem.UpdateApp) else if (status.held.isNotEmpty()) add(Problem.HeldPart)
    if (case == Case.QuotaFull || case == Case.Stale && reason == GlobalReason.QuotaFull) add(Problem.Quota)
    if (status.onlyPicked) add(Problem.OnlyPicked)
    if (!status.enabled) return@buildList
    if (case == Case.IndexFailed) add(Problem.Index)
    if (s.index?.missingVolumes?.isNotEmpty() == true && s.chosen.any { !it.mounted }) add(Problem.CardOut)
    if (s.background.interruptedAt != null) add(Problem.Interrupted)
    val stale = s.background.goodAt?.let { s.now - it >= STALE_AFTER } == true && status.totals?.let { it.pending > 0 } == true
    if (system.backgroundRestricted) add(Problem.Battery)
    else if (system.bucket == StandbyBucket.Restricted || system.bucket == StandbyBucket.Rare || stale && system.batteryOptimized) add(Problem.Standby)
    if (system.hibernates) add(Problem.Hibernation)
    if (!system.notifications || !system.problemNotices) add(Problem.Notifications)
  }
}
