package de.opennoodle.gallery.ui.motion

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween

/** A spring of spec 6.2. Views read [damping] and [stiffness]; Compose asks [MotionPolicy] for a spec. */
enum class Spring(val damping: Float, val stiffness: Float) {
  /** A photo opening and closing. */
  Flight(.64f, 1050f),

  /** A photo landing in its place: as quick, without the bounce, which grew it past its size and back. */
  Landing(1f, 1050f),

  /** Double-tap zoom, details, album and space open. */
  Photo(.82f, 380f),

  /** Pinch settle, scrubber. */
  Density(.86f, 420f),

  /** Cancelled drags, zoom and back. */
  Recoil(.75f, 420f),

  /** Years, Months, All. */
  Depth(.9f, 260f),

  /** Dock fold, tab highlight. */
  Dock(.68f, 240f),

  /** Grid reflow, pill. */
  Gentle(.635f, 300f),

  /** Toggles, selection, title roll. */
  Snappy(.69f, 600f),

  /** Press release, pops. */
  Bouncy(.41f, 380f),
  ChromeIn(.7f, 420f),
  ChromeOut(1f, 500f),

  /** Month bars. */
  Bloom(.6f, 140f),

  /** All fades. Never overshoots. */
  Fade(1f, 1600f),
  ;

  internal fun <T> spec(): FiniteAnimationSpec<T> = spring(damping, stiffness)
}

/** A duration of spec 6.2. Nothing the user waits on takes longer than [Slow]. */
enum class Duration(val millis: Int) {
  Instant(90),
  Quick(160),
  Base(240),
  Slow(400),
  PageFade(320),
  Wave(520),
  Send(560),
  Burst(780),
  Confetti(1100),
  ;

  internal fun <T> spec(): FiniteAnimationSpec<T> = tween(millis, easing = LinearOutSlowInEasing)
}

/** Between two copies of a [Duration.Send]. */
const val SEND_STAGGER_MILLIS = 28

/** The Gallery mark swirling into the dates, or back. */
const val SWIRL_MILLIS = 1_100

/** The Gallery mark coming back at the top of the Library, as on iOS (`Motion.swirlIn`). */
const val SWIRL_HOME_MILLIS = 650

/** A band of light passing over a loading grid, eased, then again (iOS `Motion.shimmer`). Never under reduced motion. */
const val SHIMMER_MILLIS = 1_600

/** A photo of a memory stays this long, and then it is the next one's turn. */
const val MEMORY_STAY_MILLIS = 5_000

/** How a predictive back gesture's progress becomes movement: the platform's curve. */
val BackCurve: Easing = CubicBezierEasing(.1f, .1f, 0f, 1f)
