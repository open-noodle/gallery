import UIMotion

/// The marks and the close button lie on the photo. They go when nothing was touched for a while, and are back as soon as something is.
struct MemoryTop: Equatable {
  private(set) var isShown = true
  private var quiet = 0.0

  /// `isQuiet`: it plays, nothing moves, and nobody needs the button to stay.
  mutating func step(_ seconds: Double, isQuiet: Bool) {
    guard isQuiet else { return wake() }
    // A stall is not time that somebody had.
    quiet += min(max(seconds, 0), 0.1)
    if quiet >= MemoryTimes.topStays { isShown = false }
  }

  mutating func wake() {
    isShown = true
    quiet = 0
  }
}
