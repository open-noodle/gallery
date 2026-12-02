package de.opennoodle.gallery.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.LibraryRowItem
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabPage
import de.opennoodle.gallery.ui.design.shell.foldsDock
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

/** The quiet group of Library and nothing else, until slice 20 draws the page around it. */
fun libraryTab(rows: () -> List<LibraryRows>) = TabPage(Tab.Library) { host -> Rows(host, rows()) }

@Composable
private fun Rows(host: TabHost, all: List<LibraryRows>) {
  val scroll = rememberScrollState()
  val policy = LocalMotionPolicy.current
  LaunchedEffect(host) { host.taps.collect { if (it.again) scroll.animateScrollTo(0, policy.movement(Spring.Gentle)) } }
  Column(
    Modifier.fillMaxSize().testTag("page:${host.tab}").foldsDock(host.dock, scroll).verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Spacer(Modifier.height(host.room.top))
    Column(
      Modifier.padding(horizontal = 14.dp, vertical = 8.dp).widthIn(max = 720.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) { for (rows in all) for (row in rows.rows()) LibraryRowItem(row, host::open) }
    Spacer(Modifier.height(host.room.bottom))
  }
}
