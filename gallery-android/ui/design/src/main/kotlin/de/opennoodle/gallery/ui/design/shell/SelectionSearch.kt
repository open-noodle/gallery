package de.opennoodle.gallery.ui.design.shell

import androidx.compose.runtime.compositionLocalOf

/**
 * The selection bar's Search (search spec 4.5, 11.1 B2), lent by App to every page with a selection bar, those that draw their own
 * too: it starts the search on the page if none is open, and opens typing with the selection kept. Null: no Search item (read-only
 * mode, a picker, or no search here).
 */
val LocalSelectionSearch = compositionLocalOf<(() -> Unit)?> { null }

/**
 * True while the page drawn is searched and the search's chrome stands its selection bar above the field (4.5): a page that draws a
 * bar of its own lets it give way. App says it for the pages it lends the chrome a selection of.
 */
val LocalBarAboveField = compositionLocalOf { false }
