import SwiftUI

#if canImport(UIKit)
import UIKit

/// Screens that work while somebody watches them keep the device awake: backup and Free up space (10.10). Counted, so two
/// of them do not undo each other.
@MainActor private enum Awake {
  static var holders = 0

  static func hold(_ isHeld: Bool) {
    holders += isHeld ? 1 : -1
    UIApplication.shared.isIdleTimerDisabled = holders > 0
  }
}
#endif

private struct KeepsScreenOn: ViewModifier {
  func body(content: Content) -> some View {
    #if canImport(UIKit)
    content.onAppear { Awake.hold(true) }.onDisappear { Awake.hold(false) }
    #else
    content
    #endif
  }
}

extension View {
  /// While it is shown.
  public func keepsScreenOn() -> some View { modifier(KeepsScreenOn()) }
}
