import SwiftUI

#if canImport(UIKit)
import UIKit

/// What keeps the device awake while somebody watches it: backup and Free up space (10.10), a memory or a slideshow that
/// plays, a video, the benchmark. Each holder says it for itself, so one letting go does not put another's screen to sleep.
@MainActor public enum KeepAwake {
  private static var holders: Set<ObjectIdentifier> = []

  /// Whether `holder` wants the screen on. Saying it twice counts once; a holder lets go before it is released.
  public static func set(_ on: Bool, by holder: AnyObject) {
    let id = ObjectIdentifier(holder)
    if on { holders.insert(id) } else { holders.remove(id) }
    UIApplication.shared.isIdleTimerDisabled = !holders.isEmpty
  }

  /// Whether anything holds it now (tests).
  public static var isHeld: Bool { !holders.isEmpty }
}

private final class Holder {}

private struct KeepsScreenOn: ViewModifier {
  @State private var holder = Holder()

  func body(content: Content) -> some View {
    content.onAppear { KeepAwake.set(true, by: holder) }.onDisappear { KeepAwake.set(false, by: holder) }
  }
}
#endif

extension View {
  /// While it is shown.
  public func keepsScreenOn() -> some View {
    #if canImport(UIKit)
    modifier(KeepsScreenOn())
    #else
    self
    #endif
  }
}
