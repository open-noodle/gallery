import CoreAPI
import Foundation

/// As the server stores them; what is not there has the server's default (`user_metadata.model.dart`).
func readPreferences(_ text: String) -> UserPreferences {
  let json = JSONObject(parsing: text) ?? .empty
  func part(_ name: String) -> Payload { Payload(json.object(name) ?? .empty) }
  var found = UserPreferences()
  found.folders = part("folders").bool("enabled", found.folders)
  found.memories = part("memories").bool("enabled", found.memories)
  found.people = part("people").bool("enabled", found.people)
  found.minimumFaces = part("people").intOrNil("minimumFaces").map { Int(clamping: $0) } ?? found.minimumFaces
  found.ratings = part("ratings").bool("enabled", found.ratings)
  found.sharedLinks = part("sharedLinks").bool("enabled", found.sharedLinks)
  found.tags = part("tags").bool("enabled", found.tags)
  found.avatarColor = part("avatar").text("color", found.avatarColor)
  return found
}

/// What `on_new_release` brings. Nil when it names no versions.
func readRelease(_ json: JSONObject) -> ServerRelease? {
  func version(_ name: String) -> String? {
    guard let json = json.object(name), let major = json.int("major"), let minor = json.int("minor"), let patch = json.int("patch")
    else { return nil }
    return "\(major).\(minor).\(patch)" + (json.int("prerelease").map { "-rc.\($0)" } ?? "")
  }
  guard let running = version("serverVersion"), let newest = version("releaseVersion") else { return nil }
  return ServerRelease(running: running, newest: newest)
}
