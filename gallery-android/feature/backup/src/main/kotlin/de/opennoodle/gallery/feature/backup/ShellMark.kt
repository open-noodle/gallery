package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings

/** What is wrong with backup while the account's picture says so, and what the button under it says. */
class Trouble(val text: String, val action: String)

/**
 * While the picture has its "!" (attention, or failing: what fails needs looking at too), the one sentence and what to press,
 * for the account sheet to say first: without them the mark was a worry with nothing behind it (iOS `ShellMark.swift`).
 */
fun Strings.trouble(said: Said, moments: Moments, now: Long): Trouble? {
  val mark = mark(said)
  if (mark != Mark.Attention && mark != Mark.Failing) return null
  return Trouble(sentence(said, moments, now), get(said.remedy?.label ?: S.backup_look))
}
