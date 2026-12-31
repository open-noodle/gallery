import CoreModel
import Testing

@MainActor struct RecentTests {
  private final class Model {
    let key: Int
    init(_ key: Int) { self.key = key }
  }

  @Test func eachHasItsOwnAndKeepsIt() {
    let recent = Recent { Model($0) }
    let one = recent.of(1), two = recent.of(2)
    #expect(one.key == 1 && two.key == 2)
    #expect(recent.of(1) === one && recent.of(2) === two)
  }

  @Test func theOnesNotUsedForLongestGo() {
    var made: [Int] = []
    let recent = Recent(3) { (key: Int) in
      made.append(key)
      return Model(key)
    }
    for key in [1, 2, 3, 1, 4] { _ = recent.of(key) }
    #expect(made == [1, 2, 3, 4])
    _ = recent.of(1)
    _ = recent.of(3)
    #expect(made == [1, 2, 3, 4], "used again they stay")
    _ = recent.of(2)
    #expect(made == [1, 2, 3, 4, 2])
    recent.clear()
    _ = recent.of(2)
    #expect(made == [1, 2, 3, 4, 2, 2])
  }
}
