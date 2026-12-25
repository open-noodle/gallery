package de.opennoodle.gallery.ui.editing

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Material's icons the drawing tools use, and no others. */
object MarkupIcons {
  val Undo = editingIcon(
    "M12.5 8c-2.65 0-5.05.99-6.9 2.6L2 7v9h9l-3.62-3.62c1.39-1.16 3.16-1.88 5.12-1.88 3.54 0 6.55 2.31 7.6 5.5l2.37-.78C21.08 11.03 17.15 8 12.5 8z",
    mirrored = true,
  )
  val Redo = editingIcon(
    "M18.4 10.6C16.55 8.99 14.15 8 11.5 8c-4.65 0-8.58 3.03-9.96 7.22L3.9 16c1.05-3.19 4.05-5.5 7.6-5.5 1.95 0 3.73.72 5.12 1.88L13 16h9V7l-3.6 3.6z",
    mirrored = true,
  )
  val Pencil = editingIcon(
    "M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04c.39-.39.39-1.02 0-1.41l-2.34-2.34c-.39-.39-1.02-.39-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z",
  )
  val Pen = editingIcon("M12 2L8.5 9.5 10 18h4l1.5-8.5L12 2zM11.2 9.2a.8.8 0 1 1 1.6 0a.8.8 0 1 1-1.6 0zM9.5 19.5h5V22h-5z", evenOdd = true)
  val Highlighter = editingIcon("M7 2h10v8l-2.5 3v3.5L9.5 19v-6L7 10V2zM9 8h6V4H9v4zM4 20.5h16V22H4z", evenOdd = true)
  val Eraser = editingIcon(
    "M15.14 3c-.51 0-1.02.2-1.41.59L2.59 14.73c-.78.77-.78 2.04 0 2.83L5.03 20h7.66l8.72-8.73c.79-.77.79-2.04 0-2.83l-4.85-4.85c-.39-.39-.91-.59-1.42-.59z" +
      "M11.86 18H5.86l-1.85-1.85 5.01-5.01 5.31 4.39L11.86 18z",
    evenOdd = true,
  )
  val Select = editingIcon("M5 2l14 11-6.3.7 3.6 7.2-2.7 1.3-3.5-7.3L5 19z")
  val Ruler = editingIcon(
    "M17.66 17.66l-1.06 1.06-.71-.71 1.06-1.06-1.94-1.94-1.06 1.06-.71-.71 1.06-1.06-1.94-1.94-1.06 1.06-.71-.71 1.06-1.06L9.7 9.7l-1.06 1.06" +
      "-.71-.71 1.06-1.06-1.94-1.94-1.06 1.06-.71-.71 1.06-1.06L4 4v14c0 1.1.9 2 2 2h14l-2.34-2.34zM7 17v-5.76L12.76 17H7z",
    evenOdd = true,
  )
  val Line = editingIcon("M4.4 21L3 19.6 19.6 3 21 4.4z")
  val Arrow = editingIcon("M9 5v2h6.59L4 18.59 5.41 20 17 8.41V15h2V5z")
  val Box = editingIcon("M3 3v18h18V3H3zm16 16H5V5h14v14z")
  val Oval = editingIcon("M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.41 0-8-3.59-8-8s3.59-8 8-8 8 3.59 8 8-3.59 8-8 8z")
  val Bubble = editingIcon("M20 2H4c-1.1 0-2 .9-2 2v18l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm0 14H6l-2 2V4h16v12z")
  val Text = editingIcon("M5 4v3h5.5v12h3V7H19V4z")
  val Signature = editingIcon("M4 7l3.94 2.63C7.4 12.1 6 14.8 6 16.5 6 18 6.9 19 8.2 19c2.6 0 5.1-3.9 5.1-3.9s-.2 2.4 1.7 2.4c1.5 0 2.5-1.3 3-2v3h2v-6h-2s-1.4 3-2.8 3c-.9 0-.6-1.9-.6-1.9L13 13s-2.9 4-4.7 4C7.8 17 8 16 8.4 15c.8-2.2 2.6-6.2 2.6-9 0-1.7-.7-3-2-3C7 3 5 5 4 7z")
  val Sticker = editingIcon(
    "M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z" +
      " M15.5 11c.83 0 1.5-.67 1.5-1.5S16.33 8 15.5 8 14 8.67 14 9.5s.67 1.5 1.5 1.5zM8.5 11c.83 0 1.5-.67 1.5-1.5S9.33 8 8.5 8 7 8.67 7 9.5 7.67 11 8.5 11z" +
      " M12 17.5c2.33 0 4.31-1.46 5.11-3.5H6.89c.8 2.04 2.78 3.5 5.11 3.5z",
  )
}

/** One of Material's icons by its path. */
fun editingIcon(path: String, mirrored: Boolean = false, evenOdd: Boolean = false): ImageVector =
  ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f, autoMirror = mirrored)
    .addPath(addPathNodes(path), if (evenOdd) PathFillType.EvenOdd else PathFillType.NonZero, fill = SolidColor(Color.Black))
    .build()
