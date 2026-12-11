package de.opennoodle.gallery.feature.widget

import androidx.glance.color.ColorProviders
import androidx.glance.material3.ColorProviders
import de.opennoodle.gallery.ui.design.theme.ColorPreset

/** Before Android has colors of its own, the app's, by day and by night. */
internal fun widgetColors(preset: ColorPreset): ColorProviders = ColorProviders(light = preset.scheme(dark = false), dark = preset.scheme(dark = true))
