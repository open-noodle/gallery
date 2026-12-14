package de.opennoodle.gallery.feature.notifications

import de.opennoodle.gallery.core.backup.NotificationAccess

/**
 * Turning notifications on (`specs/2026-12-14-mobile-notifications-design.md`, "Turning it on"): Android's question once, at a moment it
 * is worth something, the first backup done or the first memory there; and the card that says what Gallery now tells of, once, to whom
 * they are allowed already.
 */
object TurningOn {
  fun askNow(access: NotificationAccess, asked: Boolean, backedUp: Boolean, hasMemory: Boolean): Boolean =
    access == NotificationAccess.CanAsk && !asked && (backedUp || hasMemory)

  fun showCard(capable: Boolean, access: NotificationAccess, seen: Boolean, readOnly: Boolean): Boolean =
    capable && access == NotificationAccess.Granted && !seen && !readOnly
}
