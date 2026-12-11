import CoreAPI
import CoreModel
@testable import FeatureShell
import Testing

/// The app's main model, and with it every feature's, is the session's: signing out and in as somebody else makes all of it anew.
@MainActor
struct PerSessionTests {
  final class Main {
    let session: Session
    weak var before: Main?
    init(_ session: Session, before: Main?) {
      self.session = session
      self.before = before
    }
  }

  private let anna = Session(account: AccountKey(userId: RemoteId(high: 1, low: 1), local: "anna"), generation: 1)
  private let ben = Session(account: AccountKey(userId: RemoteId(high: 1, low: 2), local: "ben"), generation: 2)

  @Test func anotherAccountGetsNothingOfTheOneBefore() throws {
    let holder = PerSession<Main>()
    var made = 0
    let make: (Session) -> Main = { session in
      made += 1
      return Main(session, before: holder.value)
    }
    var first: Main? = try #require(holder.update(anna, make: make))
    #expect(holder.update(anna, make: make) === first && made == 1)
    weak var gone = first
    first = nil
    #expect(holder.update(nil, make: make) == nil && holder.value == nil)
    // Signed out, nothing holds the account's any more.
    #expect(gone == nil)
    let second = try #require(holder.update(ben, make: make))
    #expect(second.session == ben && made == 2)
    // Nor while the next is made.
    #expect(second.before == nil)
    let third = try #require(holder.update(anna, make: make))
    #expect(third.session == anna && third !== second && third.before == nil && made == 3)
  }

  @Test func theSameAccountSignedInAgainIsAnotherSessionToo() throws {
    let holder = PerSession<Main>()
    let first = try #require(holder.update(anna) { Main($0, before: nil) })
    let again = Session(account: anna.account, generation: 3)
    #expect(try #require(holder.update(again) { Main($0, before: nil) }) !== first)
  }

  @Test func aNewLanguageMakesItAnewForTheSameSession() throws {
    let holder = PerSession<Main>()
    let first = try #require(holder.update(anna) { Main($0, before: nil) })
    #expect(try #require(holder.update(anna, again: true) { Main($0, before: nil) }) !== first)
  }
}
