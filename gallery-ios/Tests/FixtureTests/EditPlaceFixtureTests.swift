import CoreModel
import Foundation
import Testing

/// Where a photo is edited, the same in both apps: on the server, on this device, or nowhere.
struct EditPlaceFixtureTests {
  static let suite = Fixtures.suite("edit_place")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 22)
    #expect(Self.suite.cases.allSatisfy { $0.tags == ["fork"] && !$0.steps.isEmpty })
  }

  private static let kinds: [String: EditorFacts.Kind] = [
    "image": .image, "video": .video, "motion": .motion, "animated": .animated, "unsupported": .unsupported,
  ]

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      #expect(s.fn == "editPlace", "no runner for \(s.fn)")
      func flag(_ name: String) throws -> Bool { try #require(s.input[name] as? Bool) }
      let kind = try #require(s.input["kind"] as? String)
      var facts = EditorFacts(
        kind: try #require(Self.kinds[kind]), isOnServer: try flag("onServer"), isOwner: true,
        durationSeconds: 12)
      facts.isOnDevice = try flag("onDevice")
      facts.isOffline = try flag("offline")
      facts.isEditedOnServer = try flag("edited")
      facts.isTrashed = try flag("trashed")
      facts.isLocked = try flag("locked")
      facts.isReadOnly = try flag("readOnly")
      #expect(editPlace(facts)?.rawValue == s.expected as? String, "\(c.id)")
      // A photo of this device needs nothing of the server, whatever it can do.
      let tools = editorTools(facts, .none).filter { $0.value != .hidden }
      #expect(tools == (s.expected as? String == "device" ? [.looks: .available, .transform: .available, .adjust: .available, .lenses: .available, .markup: .available] : [:]))
    }
  }
}
