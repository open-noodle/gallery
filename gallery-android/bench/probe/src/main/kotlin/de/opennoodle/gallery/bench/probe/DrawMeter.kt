package de.opennoodle.gallery.bench.probe

import android.os.Debug

/**
 * Counts what the main thread allocates inside a screen's drawing code. The screen's benchmark host wraps its `onDraw` in
 * [draw]; anything a framework allocates around it stays out.
 */
class DrawMeter {
  private var counting = false
  private var frames = 0
  private var objects = 0L
  private var bytes = 0L
  private var worst = 0

  fun draw(body: () -> Unit) {
    if (!counting) return body()
    val objects0 = threadObjects()
    val bytes0 = threadBytes()
    body()
    val made = threadObjects() - objects0
    bytes += threadBytes() - bytes0
    objects += made
    worst = maxOf(worst, made)
    frames++
  }

  internal fun begin() {
    frames = 0
    objects = 0
    bytes = 0
    worst = 0
    start()
    counting = true
  }

  internal fun end(): Drawing {
    counting = false
    stop()
    return Drawing(frames, objects, bytes, worst)
  }

  // Deprecated in favour of profilers, which cannot be asked about one section of one thread. ART still counts.
  @Suppress("DEPRECATION")
  private fun start() = Debug.startAllocCounting()

  @Suppress("DEPRECATION")
  private fun stop() = Debug.stopAllocCounting()

  @Suppress("DEPRECATION")
  private fun threadObjects() = Debug.getThreadAllocCount()

  @Suppress("DEPRECATION")
  private fun threadBytes() = Debug.getThreadAllocSize()
}
