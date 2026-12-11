/// The viewer's settings (Android's appendix C), with their defaults.
public struct ViewerSettings: Hashable, Codable, Sendable {
  public var loadOriginal = false
  public var tapToNavigate = false
  public var autoplay = true
  public var loop = true
  public var originalVideo = false
  /// Only where the server makes the small copies.
  public var dataSaver = true
  /// Prefer remote images: the server's copy although the device has one.
  public var preferRemote = false
  /// Videos are muted until the sound button is used, instead of following the silent switch.
  public var startsMuted = false
  /// Apple's text recognition on the photo in front; on, as in the system's Photos app.
  public var liveText = true
  /// HDR photos at their full brightness, brighter than the rest of the screen; off, as bright as everything else.
  public var hdr = false
  public init() {}
}
