import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import UITimeline

/// A picture just chosen for somebody, until the server has cut its own.
@MainActor struct ChosenFaceTests {
  struct NoFaces: FacePictures { func picture(of ref: PersonRef, version: String?) async -> Data? { nil } }
  let ann = PersonRef(RemoteId(high: 1, low: 1))

  @Test func itIsDrawnForEveryVersionUpToTheAnswersAndNotForALaterOne() {
    let faces = Faces(NoFaces()), data = Data("chosen".utf8)
    #expect(faces.chosen(ann, nil) == nil)
    faces.choose(ann, data, version: "2026-02-02T00:00:00.000Z")
    #expect(faces.chosen(ann, nil)?.data == data, "search names no version")
    #expect(faces.chosen(ann, "2026-01-01T00:00:00.000Z")?.data == data, "an older list")
    #expect(faces.chosen(ann, "2026-02-02T00:00:00.000Z")?.data == data)
    #expect(faces.chosen(ann, "2026-02-02T00:00:01.000Z") == nil, "the server's own picture")
    #expect(faces.chosen(PersonRef(ann.id, space: RemoteId(high: 2, low: 2)), nil) == nil, "a space has its own")
  }

  @Test func anotherChoiceIsDrawnAnew() {
    let faces = Faces(NoFaces())
    faces.choose(ann, Data("a".utf8), version: nil)
    let first = faces.chosen(ann, "2026")?.turn
    faces.choose(ann, Data("b".utf8), version: nil)
    #expect(faces.chosen(ann, "2026")?.turn != first)
  }
}
