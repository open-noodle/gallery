/// Whose server it is, by what `GET /server/features` says. Every other place asks this one. A version tells nothing: Immich
/// numbers on its own and will have one that a Gallery could have. Gallery has sent `peopleStatistics` since 4.56.0 and
/// `syncRequestTypes` since 5.2.3; Immich has never sent either (gallery-android/fixtures/server_facts).
public enum ServerKind: Sendable {
  /// Its features were not read, which is not "no": nothing of Gallery's is offered or asked for until they are.
  case unknown
  case stock, gallery

  public init(featuresRead: Bool, declaredSyncTypes: Set<String>?, peopleStatistics: Bool?) {
    self = declaredSyncTypes != nil || peopleStatistics != nil ? .gallery : featuresRead ? .stock : .unknown
  }
}
