package de.opennoodle.gallery.core.media

import android.content.Context
import android.content.Intent
import android.provider.MediaStore

/**
 * The packages of the apps that open as the phone's camera. Apps that only have a camera inside, such as messengers, do not
 * declare it. The manifest's `<queries>` lets this app see them, here and as the owners of their photos.
 */
fun cameraApps(context: Context): Set<String> =
  context.packageManager.queryIntentActivities(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), 0).mapTo(HashSet()) { it.activityInfo.packageName }
