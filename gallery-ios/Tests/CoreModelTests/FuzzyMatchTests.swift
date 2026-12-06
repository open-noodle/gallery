import Testing
@testable import CoreModel

/// Fuzzy matching (search spec 6.7), as the pickers' search fields use it (6.5) and typing will: every typed word matches some
/// word of the name, in any order, by its start, as the end of a number, or with one typo.
struct FuzzyMatchTests {
  /// Given names from the library, when the spec's examples are typed, then they are found.
  @Test(arguments: [
    ("2024 summer", "Summer 2024"), ("summer 2024", "Summer 2024"), ("sumer 24", "Summer 2024"), ("kyto", "Kyoto"),
    ("kyto", "#kyoto-trip"), ("x100", "Fujifilm X100V"), ("pro iphone", "Apple iPhone 15 Pro"), ("lisbn", "Lisbon"),
    ("trip kyoto", "#kyoto-trip"), ("24", "Summer 2024"),
  ])
  func theSpecsExamplesAreFound(typed: String, name: String) {
    #expect(Fuzzy.score(name, typed) != nil, "\(typed) → \(name)")
  }

  /// Given a word of the name, then each kind of single typo is forgiven: missing, extra, wrong and swapped letters.
  @Test(arguments: ["kyoo", "kyotto", "kxoto", "ykoto", "kyoot"])
  func oneTypoOfEachKind(typed: String) {
    #expect(Fuzzy.score("Kyoto", typed) != nil, "\(typed)")
  }

  /// Given two typos, a typo in a word of fewer than three letters, a number that is not an ending, or a word that matches
  /// nothing, then there is no match.
  @Test(arguments: [("kxotx", "Kyoto"), ("kx", "Kyoto"), ("yo", "Kyoto"), ("02", "Summer 2024"), ("kyoto zz", "Kyoto"), ("a", "Ben")])
  func whatDoesNotMatch(typed: String, name: String) {
    #expect(Fuzzy.score(name, typed) == nil, "\(typed) ↛ \(name)")
  }

  /// Case and diacritics are ignored both ways.
  @Test func diacriticsAndCaseAreFolded() {
    #expect(Fuzzy.score("Émile", "emile") != nil && Fuzzy.score("Avila", "ÁVILA") != nil && Fuzzy.score("Zürich", "ZURICH") != nil)
    #expect(Fuzzy.score("São Paulo", "paulo sao") != nil)
  }

  /// Matches rank by the words matched by their start, then exactness, then count; equals keep the list's order. With nothing
  /// typed every item is kept, in the list's own order.
  @Test func ranking() {
    let people: [(String, Int?)] = [("Hanna", 20), ("Annabel", 9), ("Anna", 2), ("Ben", 50)]
    func ranked(_ typed: String, _ list: [(String, Int?)] = people) -> [String] {
      Fuzzy.ranked(list, typed, name: \.0, count: \.1).map(\.0)
    }
    #expect(ranked("anna") == ["Anna", "Annabel", "Hanna"])
    #expect(ranked("") == ["Hanna", "Annabel", "Anna", "Ben"])
    #expect(ranked("  ") == ["Hanna", "Annabel", "Anna", "Ben"])
    #expect(ranked("anna", [("Anna B", 1), ("Anna C", 5), ("Anna D", nil)]) == ["Anna C", "Anna B", "Anna D"])
    #expect(ranked("anna", [("Anna D", nil), ("Anna E", nil)]) == ["Anna D", "Anna E"])
    // Two words by their start beat one by its start and one by a typo.
    #expect(ranked("sum 20", [("Sumer 2024", 1), ("Summer 2024", 1)]) == ["Sumer 2024", "Summer 2024"])
    #expect(ranked("sumer 2024", [("Summer 2024", 9), ("Sumer 2024", 1)]) == ["Sumer 2024", "Summer 2024"])
  }

  /// Return's exact match (search spec 6.7): the whole name, case and diacritics ignored, a tag's # too; nothing less.
  @Test func theSameName() {
    #expect(Fuzzy.isSame("Kyoto", "KYOTO") && Fuzzy.isSame("Zürich", "zurich") && Fuzzy.isSame("kyoto-trip", "#Kyoto-Trip"))
    #expect(Fuzzy.isSame("São Paulo", " sao  paulo "))
    #expect(!Fuzzy.isSame("Kyoto", "kyo") && !Fuzzy.isSame("Kyoto 2023", "kyoto") && !Fuzzy.isSame("Kyoto", "kyto"))
    #expect(!Fuzzy.isSame("", "") && !Fuzzy.isSame("Kyoto", " "))
  }

  /// The three-letter floor (search spec 11): a typo is forgiven only from three letters typed, so two letters match only by
  /// the start of a word.
  @Test func theThreeLetterFloor() {
    #expect(Fuzzy.score("Ben", "bn") == nil && Fuzzy.score("Ben", "eb") == nil && Fuzzy.score("Ben", "be") != nil)
    #expect(Fuzzy.score("Ben", "bne") != nil && Fuzzy.score("Bend", "bnd") != nil)
    // A typo in the first letter needs four letters (tuned against noise, search spec 11): "jun" is not "Untagged", "anna"
    // is "Hanna", and the first two swapped stay a typo.
    #expect(Fuzzy.score("Untagged", "jun") == nil && Fuzzy.score("Hanna", "anna") != nil && Fuzzy.score("Ben", "ebn") != nil)
    // Numbers have no typos: 2022 is not 2023.
    #expect(Fuzzy.score("2023", "2022") == nil && Fuzzy.score("Summer 2024", "2025") == nil && Fuzzy.score("2024", "024") != nil)
  }

  /// Words are split at anything that is not a letter or a digit, after folding.
  @Test func words() {
    #expect(Fuzzy.words("#Kyoto-trip 2024!") == ["kyoto", "trip", "2024"])
    #expect(Fuzzy.words("  ") == [])
  }
}
