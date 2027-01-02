import Foundation
import Testing
@testable import GalleryStrings

/// "a" or "az", as `fixtures/hungarian_article` has it for both apps and the web.
struct HungarianArticleTests {
  private struct Fixture: Decodable {
    struct Case: Decodable { let id: String, steps: [Step] }
    struct Step: Decodable { let input: [String: String], expected: String? }
    let cases: [Case]
  }

  @Test func replay() throws {
    let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../..").standardized
    let file = repo.appendingPathComponent("gallery-android/fixtures/hungarian_article/hungarian_article.json")
    let cases = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: file)).cases
    #expect(!cases.isEmpty)
    for c in cases {
      for step in c.steps {
        let next = try #require(step.input["next"])
        #expect(HungarianArticle.before(next.unicodeScalars[...]) == step.expected, "\(c.id): \(next)")
      }
    }
  }
}
