import CoreModel
import Testing

struct VisibleWordsTests {
  @Test(arguments: [
    ("time went it snowed the whole time", "snowed", "snowed" as String?),
    ("found the ones with the red car we rented", "car, Red", "red car"),
    ("sa première dent et souriait", "premiere dent", "première dent"),
    ("Mamas Fahrrad-Tour am Meer", "Fahrrad-Tour", "Fahrrad-Tour"),
    // Not typed: "rain" for "rained".
    ("weekend it rained", "rain", nil), ("weekend it rained", "", nil), ("a red car", "a red car", nil),
  ])
  func onlyTypedWordsAreKept(_ left: String, _ answer: String, _ kept: String?) { #expect(VisibleWords.picked(answer, from: left) == kept) }
}
