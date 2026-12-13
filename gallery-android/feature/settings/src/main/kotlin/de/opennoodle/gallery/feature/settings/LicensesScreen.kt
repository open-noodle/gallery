package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** A part of the app and the license it comes under, with where that is written. */
data class License(val name: String, val version: String, val license: String, val url: String) {
  companion object {
    /** The list the build writes: one per line, tabs between. */
    fun parse(text: String): List<License> = text.lines().mapNotNull { line ->
      val parts = line.split('\t')
      if (parts.size < 4) null else License(parts[0], parts[1], parts[2], parts[3])
    }
  }
}

@Composable
fun LicensesScreen(licenses: List<License>?, onOpen: (String) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
  LargePage(tr(S.licenses), onBack, modifier) {
    if (licenses == null) LoadingSpinner()
    else Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)), Alignment.TopCenter) {
      LazyColumn(Modifier.widthIn(max = 528.dp).fillMaxWidth().testTag("licenses-list"), contentPadding = PaddingValues(top = largePageTop(), bottom = largePageBottom())) {
        items(licenses) {
          Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(it.url.isNotEmpty(), role = Role.Button) { onOpen(it.url) }.padding(horizontal = 24.dp, vertical = 10.dp)) {
            Text(listOf(it.name, it.version).filter(String::isNotEmpty).joinToString(" "), style = MaterialTheme.typography.bodyLarge)
            Text(it.license, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
    }
  }
}
