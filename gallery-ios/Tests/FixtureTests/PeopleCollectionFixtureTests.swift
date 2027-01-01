import CoreModel
import Foundation
import Testing

struct PeopleCollectionFixtureTests {
  @Test(arguments: Fixtures.suite("people_collections").cases)
  func replay(_ scenario: Fixtures.Case) throws {
    for step in scenario.steps {
      #expect(step.fn == "canCreatePeopleCollection")
      let name = try #require(step.input["name"] as? String)
      let ids = try #require(step.input["personIds"] as? [String])
      let allowed = try #require((step.expected as? [String: Bool])?["allowed"])
      let collection = PeopleCollection(name: name, personIds: ids)
      let existing = try existingGroups(step)
      #expect(collection.canAdd(to: existing) == allowed, "\(name), \(ids.count) people, \(existing?.count ?? -1) saved")
    }
  }

  private func existingGroups(_ step: Fixtures.Step) throws -> [PeopleCollection]? {
    if step.input["existing"] is NSNull { return nil }
    let ids = try #require(step.input["existing"] as? [[String]])
    let count = step.input["existingCount"] as? Int ?? 0
    return ids.map { PeopleCollection(name: "Saved", personIds: $0) } + (0..<count).map { index in
      let member = String(format: "dddd0000-0000-4000-8000-%012d", index)
      return PeopleCollection(name: "Saved \(index)", personIds: ["dddd1111-1111-4111-8111-111111111111", member])
    }
  }
}
