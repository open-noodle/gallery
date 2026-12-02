package de.opennoodle.gallery.core.api

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** What the user chose on this device (appendix C). Survives sign-out. Each slice adds its own, with the default. */
@Serializable
data class AppSettings(
  val theme: ThemeChoice = ThemeChoice.System,
  /** By name; one this version does not have is the first. */
  val primaryColor: String = "Indigo",
  val dynamicColor: Boolean = false,
  val colorfulInterface: Boolean = true,
  val spacesInDock: Boolean = true,
  val haptics: Boolean = true,
  val readOnly: Boolean = false,
  /** Tell when backup has stopped. */
  val staleNotice: Boolean = true,
  /** The first run has asked for what it needs. */
  val introduced: Boolean = false,
  /** Offers what helps to look into a problem, such as what is stored of a photo. */
  val troubleshooting: Boolean = false,
  /** The last "What's new" that was shown, or came with a sign-in. Empty: none. */
  val seenRelease: String = "",
  val peopleSort: PeopleSort = PeopleSort.PhotoCount,
  val peopleFilter: PeopleFilter = PeopleFilter.All,
)

@Serializable
enum class ThemeChoice { System, Light, Dark }

interface AppSettingsPort {
  val state: StateFlow<AppSettings>

  /** Takes effect at once and is stored soon after, in order. */
  fun change(edit: (AppSettings) -> AppSettings)
}
