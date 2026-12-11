import CoreModel
import Foundation

/// What belongs to one session: made at its sign-in and dropped at its end, so that nothing of one account is there for the next.
@MainActor public final class PerSession<Value: AnyObject> {
  public private(set) var value: Value?
  public private(set) var session: Session?

  public init() {}

  /// Nobody is signed in.
  public func end() {
    value = nil
    session = nil
  }

  /// The value of `session`, made anew when it is another session than the last, or when `again` asks for it. Nil while nobody is
  /// signed in.
  @discardableResult
  public func update(_ session: Session?, again: Bool = false, make: (Session) -> Value) -> Value? {
    guard let session else {
      end()
      return nil
    }
    if let value, self.session == session, !again { return value }
    // The last one goes before the next is made: two never live at once.
    value = nil
    let made = make(session)
    value = made
    self.session = session
    return made
  }
}
