import CoreModel
import CoreREST
import Testing
@testable import FeatureFolders

/// The tree as Flutter's `FolderService.getFolderStructure` builds it, and what the page reads off it (36.1).
struct FolderTreeTests {
  private func names(_ tree: FolderTree, _ path: String, _ order: FolderOrder = .ascending) -> [String] {
    tree.folders(in: path, order).map(\.name)
  }

  @Test func foldersAreBuiltFromThePathsThatHoldPhotos() {
    let tree = FolderTree(paths: ["/a/b", "/a/c", "/d", "x/y", "/", "/a/b", "//a///c/", ""])
    #expect(names(tree, "/") == ["a", "d", "x"])
    #expect(names(tree, "/a") == ["b", "c"])
    #expect(names(tree, "/x") == ["y"])
    #expect(names(tree, "/a/b").isEmpty)
    #expect(tree.folders(in: "/", .ascending).map(\.folders) == [2, 0, 1])
    #expect(tree.folders(in: "/a", .ascending).map(\.path) == ["/a/b", "/a/c"])
  }

  @Test func downIsTheSameReversed() {
    let tree = FolderTree(paths: ["/b", "/a", "/c/z", "/c/y"])
    #expect(names(tree, "/", .descending) == ["c", "b", "a"])
    #expect(names(tree, "/c", .descending) == ["z", "y"])
  }

  /// As Dart compares: by UTF-16 unit, so capitals first and two spellings of "é" are two folders.
  @Test func namesCompareAsDartDoes() {
    let composed = "\u{E9}", decomposed = "e\u{301}"
    let tree = FolderTree(paths: ["/a", "/B", "/\(composed)", "/\(decomposed)", "/🐈", "/דוד", "/10", "/9"])
    #expect(names(tree, "/") == ["10", "9", "B", "a", decomposed, composed, "דוד", "🐈"])
  }

  @Test func anyNameIsKeptAsItCame() {
    let long = String(repeating: "very long name ", count: 40)
    let tree = FolderTree(paths: ["/mnt/\(long)/ש ב", "/mnt/a b%20c#?&", "/mnt/\\windows\\x"])
    #expect(names(tree, "/mnt") == ["\\windows\\x", "a b%20c#?&", long])
    #expect(names(tree, "/mnt/\(long)") == ["ש ב"])
    #expect(tree.has("/mnt/\(long)/ש ב"))
    // A slash with an accent on it is one character to Swift and still a slash on the disk.
    #expect(FolderTree.names("/a/\u{301}b") == ["a", "\u{301}b"])
    #expect(!FolderTree(paths: ["/\u{E9}"]).has("/e\u{301}"))
  }

  @Test func onlyFoldersOfTheTreeExist() {
    let tree = FolderTree(paths: ["/a/b/c"])
    #expect(tree.has("/") && tree.has("/a") && tree.has("/a/b") && tree.has("/a/b/c"))
    #expect(!tree.has("/b") && !tree.has("/a/c") && !tree.has("/a/b/c/d"))
    #expect(FolderTree.empty.has("/") && !FolderTree.empty.has("/a"))
  }

  @Test func theServerIsAskedAsFlutterAsks() {
    #expect(FolderTree.query("/") == "/")
    #expect(FolderTree.query("/mnt/photos") == "mnt/photos")
    #expect(FolderTree.query("/mnt/🐈 & ש") == "mnt/🐈 & ש")
    #expect(FolderTree.parent("/a/b") == "/a" && FolderTree.parent("/a") == "/" && FolderTree.parent("/") == nil)
  }

  @Test func crumbsLeadFromTheTop() {
    #expect(FolderTree.crumbs("/") == [FolderCrumb(name: nil, path: "/")])
    #expect(FolderTree.crumbs("/a/b") == [
      FolderCrumb(name: nil, path: "/"), FolderCrumb(name: "a", path: "/a"), FolderCrumb(name: "b", path: "/a/b"),
    ])
  }

  /// The top and the folder itself always show; the fold is in the middle, nearer folders kept longer.
  @Test func crumbsFoldInTheMiddle() {
    let crumbs = FolderTree.crumbs("/1/2/3/4/5/6")
    func shown(_ room: Int) -> [String] {
      CrumbFold.fold(crumbs, room: room).map { step in
        switch step {
        case let .crumb(c): c.name ?? "top"
        case let .folded(hidden): "[" + hidden.map { $0.name ?? "top" }.joined(separator: " ") + "]"
        }
      }
    }
    #expect(shown(7) == ["top", "1", "2", "3", "4", "5", "6"])
    #expect(shown(6) == ["top", "1", "[2 3]", "4", "5", "6"])
    #expect(shown(4) == ["top", "[1 2 3 4]", "5", "6"])
    #expect(shown(3) == ["top", "[1 2 3 4 5]", "6"])
    #expect(shown(1) == shown(3))
    #expect(CrumbFold.fold(Array(crumbs.prefix(2)), room: 3).count == 2)
  }

  @Test func photosGoByDateThenName() {
    let id = { (n: UInt64) in RemoteId(high: 0, low: n) }
    let photos = [
      FolderPhoto(id: id(1), name: "b", createdAt: 20), FolderPhoto(id: id(2), name: "a", createdAt: 20),
      FolderPhoto(id: id(3), name: "z", createdAt: 10), FolderPhoto(id: id(4), name: "a", createdAt: 20),
    ]
    #expect(sortedPhotos(photos, .ascending).map(\.id.low) == [3, 2, 4, 1])
    #expect(sortedPhotos(photos, .descending).map(\.id.low) == [1, 4, 2, 3])
  }
}
