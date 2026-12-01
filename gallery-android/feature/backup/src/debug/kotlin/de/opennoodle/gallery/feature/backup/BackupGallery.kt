package de.opennoodle.gallery.feature.backup

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack

/** Every state of every page, for looking. In debug builds only, so its own words stay English. */
@Composable
fun BackupGallery() {
  var shown by rememberSaveable { mutableStateOf<String?>(null) }
  val pages = Pages.status + Pages.others
  OnBack(BackLayer.Page, shown != null) { shown = null }
  val page = shown?.let(pages::get)
  CompositionLocalProvider(LocalDevicePictures provides PlainPictures) {
    if (page != null) {
      key(shown) { page() }
    } else {
      LazyColumn(Modifier.fillMaxSize().padding(top = largePageTop() - 60.dp, bottom = largePageBottom())) {
        items(pages.keys.toList()) { name ->
          Text(name, Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { shown = name }.testTag("state:$name").padding(16.dp), style = MaterialTheme.typography.bodyLarge)
        }
      }
    }
  }
}
