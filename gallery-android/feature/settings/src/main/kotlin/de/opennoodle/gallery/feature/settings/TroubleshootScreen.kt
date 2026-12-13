package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.Inspected
import de.opennoodle.gallery.core.api.StoredFacts
import de.opennoodle.gallery.core.api.StoredIn
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

sealed interface Troubleshooting {
  data object Loading : Troubleshooting

  /** Not here any more, or not to be shown. */
  data object Gone : Troubleshooting

  data class Found(val photo: Inspected) : Troubleshooting
}

/** What is stored of one photo, and of those with its bytes (`asset_troubleshoot.page.dart`). */
@Composable
fun TroubleshootScreen(state: Troubleshooting, onBack: () -> Unit, modifier: Modifier = Modifier) {
  FormPage(modifier, tr(S.asset_troubleshoot), onBack) {
    when (state) {
      Troubleshooting.Loading -> LoadingSpinner(Modifier.height(96.dp))
      Troubleshooting.Gone -> Text(tr(S.settings_photo_gone), Modifier.testTag("gone"))
      is Troubleshooting.Found -> {
        val photo = state.photo
        SelectionContainer {
          Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            photo.own.forEach { Facts(it) }
            GroupHeading(tr(S.matching_assets))
            for (place in StoredIn.entries) {
              val found = photo.matching.filter { it.place == place }
              found.forEach { Facts(it) }
              // What the photo itself is, it need not be found as.
              if (found.isEmpty() && photo.own.none { it.place == place }) Text(
                tr(
                  when (place) {
                    StoredIn.Device -> if (photo.hasChecksum) S.no_local_assets_found else S.no_checksum_local
                    StoredIn.Server -> if (photo.hasChecksum) S.no_remote_assets_found else S.no_checksum_remote
                  },
                ),
                Modifier.testTag("none:$place"), color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun Facts(stored: StoredFacts) {
  Surface(Modifier.fillMaxWidth().testTag("facts:${stored.place}"), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHigh) {
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
      Text(
        tr(if (stored.place == StoredIn.Device) S.local else S.remote), Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
      )
      for ((name, value) in stored.facts) {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, Arrangement.spacedBy(12.dp)) {
          Text(name, Modifier.weight(2f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
          Text(
            value ?: tr(S.not_available), Modifier.weight(3f), style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }
}
