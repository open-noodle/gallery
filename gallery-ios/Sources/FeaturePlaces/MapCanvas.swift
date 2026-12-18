#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit
#if canImport(MapLibre)
import MapLibre
#endif

/// Moves a map from outside: the page's buttons, the list that stands in for it, and the start.
@MainActor public final class MapControl {
  fileprivate var fit: ((MapBounds, Bool) -> Void)?
  fileprivate var center: ((Coordinate, Double?, Bool) -> Void)?
  fileprivate var zoom: ((Double, Bool) -> Void)?
  fileprivate var userDot: ((Bool) -> Void)?
  public var isReady: Bool { fit != nil }
  public init() {}

  public func show(_ bounds: MapBounds, animated: Bool = true) { fit?(bounds, animated) }
  public func move(to place: Coordinate, zoom: Double? = nil, animated: Bool = true) { center?(place, zoom, animated) }
  public func zoom(by steps: Double, animated: Bool = true) { zoom?(steps, animated) }
  /// The phone's own dot, once the user allowed it: MapLibre would ask by itself otherwise.
  public func showUser(_ on: Bool) { userDot?(on) }
}

/// A name to be given with the map, and where it leads.
struct MapCredit: Hashable {
  let name: String
  let url: URL?

  #if canImport(MapLibre)
  /// Nobody's name comes twice; the style's own "Improve this map" link is not a credit.
  static func of(_ infos: [MLNAttributionInfo]) -> [MapCredit] {
    var seen = Set<String>()
    return infos.compactMap { info in
      let name = info.title.string.trimmingCharacters(in: .whitespacesAndNewlines)
      guard !name.isEmpty, !info.isFeedbackLink, seen.insert(name).inserted else { return nil }
      return MapCredit(name: name, url: info.url.flatMap { $0.scheme.map { ["https", "http"].contains($0) } == true ? $0 : nil })
    }
  }
  #endif
}

/// The map, drawn by MapLibre from the server's style and nothing else (I4). Without a style there is no map view at all,
/// because MapLibre falls back to a demonstration style of its own, from a host the server did not name.
struct MapCanvas: View {
  let style: URL
  var clusters: [MapCluster] = []
  /// The marker a cluster shows, for its picture and its words.
  var marker: (MapCluster) -> MapMarker? = { _ in nil }
  var picture: (RemoteId, Int) async -> CGImage? = { _, _ in nil }
  var pin: Coordinate?
  let control: MapControl
  /// Where it starts; the whole earth without.
  var start: MapBounds?
  var startAt: (Coordinate, Double)?
  var bottomInset: CGFloat = 0
  var onRest: (MapBounds, Double) -> Void = { _, _ in }
  var onTap: ((MapCluster) -> Void)?
  var onPick: ((Coordinate) -> Void)?
  var onStyle: (Bool) -> Void = { _ in }
  /// Who made the map, as the style's sources name them; the page shows them, because the license asks for it.
  var onCredits: ([MapCredit]) -> Void = { _ in }

  var body: some View {
    #if canImport(MapLibre)
    MapLibreCanvas(canvas: self)
    #else
    Color.secondary.opacity(0.1)
    #endif
  }
}

#if canImport(MapLibre)
private struct MapLibreCanvas: UIViewRepresentable {
  let canvas: MapCanvas
  @Environment(\.strings) private var strings
  @Environment(\.accessibilityReduceMotion) private var reduced

  func makeCoordinator() -> Coordinator { Coordinator(strings) }

  func makeUIView(context: Context) -> MLNMapView {
    MapNetwork.prepare()
    let map = StillMapView(frame: .zero, styleURL: canvas.style)
    let c = context.coordinator
    c.canvas = canvas
    c.strings = strings
    map.delegate = c
    // A photo map: north stays up, as in Flutter (`map.widget.dart`).
    map.isRotateEnabled = false
    map.isPitchEnabled = false
    map.compassView.isHidden = true
    // The credits the style's licenses ask for are the page's to show (`MapCredit`): MapLibre's own button sat out of sight.
    map.attributionButton.isHidden = true
    map.automaticallyAdjustsContentInset = false
    map.accessibilityLabel = strings(S.map)
    if let at = canvas.startAt {
      map.setCenter(CLLocationCoordinate2D(latitude: at.0.latitude, longitude: at.0.longitude), zoomLevel: at.1, animated: false)
    } else if let start = canvas.start {
      c.fit(map, start, animated: false)
    } else {
      map.zoomLevel = 0
    }
    if canvas.onPick != nil {
      let tap = UITapGestureRecognizer(target: c, action: #selector(Coordinator.picked(_:)))
      tap.delegate = c
      map.addGestureRecognizer(tap)
    }
    c.attach(map, canvas.control)
    return map
  }

  func updateUIView(_ map: MLNMapView, context: Context) {
    let c = context.coordinator
    c.canvas = canvas
    c.strings = strings
    c.reduced = reduced
    if map.styleURL != canvas.style { map.styleURL = canvas.style }
    if map.contentInset.bottom != canvas.bottomInset {
      // Moves the camera, but the user moved nothing: the photos listed stay those of where they looked.
      c.isInsetting = true
      defer { c.isInsetting = false }
      map.setContentInset(UIEdgeInsets(top: 0, left: 0, bottom: canvas.bottomInset, right: 0), animated: false, completionHandler: nil)
    }
    c.show(canvas.clusters, on: map)
    c.place(canvas.pin, on: map)
  }

  static func dismantleUIView(_ map: MLNMapView, coordinator: Coordinator) {
    coordinator.pictures.removeAll()
    map.delegate = nil
  }

  @MainActor final class Coordinator: NSObject, @preconcurrency MLNMapViewDelegate, UIGestureRecognizerDelegate {
    var canvas: MapCanvas?
    var strings: Strings
    var reduced = false
    /// The map is given room for what lies over it; what it shows is not another place.
    var isInsetting = false
    private var shown: [String: ClusterMark] = [:]
    private var pinMark: MLNPointAnnotation?
    /// Pictures of markers while the map is up; they go with it.
    var pictures: [RemoteId: UIImage] = [:]
    private var order: [RemoteId] = []
    static let mostPictures = 300

    init(_ strings: Strings) { self.strings = strings }

    func attach(_ map: MLNMapView, _ control: MapControl) {
      control.fit = { [weak self, weak map] bounds, animated in
        guard let self, let map else { return }
        fit(map, bounds, animated: animated && !reduced)
      }
      control.center = { [weak self, weak map] place, zoom, animated in
        guard let self, let map else { return }
        let at = CLLocationCoordinate2D(latitude: place.latitude, longitude: place.longitude)
        map.setCenter(at, zoomLevel: zoom ?? map.zoomLevel, animated: animated && !reduced)
      }
      control.zoom = { [weak self, weak map] steps, animated in
        guard let self, let map else { return }
        map.setZoomLevel(min(max(map.zoomLevel + steps, map.minimumZoomLevel), map.maximumZoomLevel), animated: animated && !reduced)
      }
      control.userDot = { [weak map] on in map?.showsUserLocation = on }
    }

    func fit(_ map: MLNMapView, _ b: MapBounds, animated: Bool) {
      // One photo has no size: show it at street level.
      if b.north - b.south < 0.0001, abs(b.east - b.west) < 0.0001 {
        map.setCenter(CLLocationCoordinate2D(latitude: b.south, longitude: b.west), zoomLevel: 14, animated: animated)
        return
      }
      let bounds = MLNCoordinateBoundsMake(
        CLLocationCoordinate2D(latitude: b.south, longitude: b.west), CLLocationCoordinate2D(latitude: b.north, longitude: b.east))
      map.setVisibleCoordinateBounds(
        bounds, edgePadding: Self.room(map.bounds.size), animated: animated, completionHandler: nil)
    }

    static func room(_ size: CGSize) -> UIEdgeInsets {
      let room = MapFit.padding(width: size.width, height: size.height)
      return UIEdgeInsets(top: room.top, left: room.left, bottom: room.bottom, right: room.right)
    }

    /// Only what changed: a cluster is the same while its newest photo and its count are.
    func show(_ clusters: [MapCluster], on map: MLNMapView) {
      var next: [String: ClusterMark] = [:]
      var added: [ClusterMark] = []
      for cluster in clusters {
        guard let marker = canvas?.marker(cluster) else { continue }
        let key = "\(marker.asset) \(cluster.count)"
        if let kept = shown[key] {
          next[key] = kept
          continue
        }
        let mark = ClusterMark(cluster, marker)
        next[key] = mark
        added.append(mark)
      }
      let gone = shown.filter { next[$0.key] == nil }.map(\.value)
      if !gone.isEmpty { map.removeAnnotations(gone) }
      if !added.isEmpty { map.addAnnotations(added) }
      shown = next
    }

    func place(_ pin: Coordinate?, on map: MLNMapView) {
      guard let pin else {
        if let pinMark { map.removeAnnotation(pinMark) }
        pinMark = nil
        return
      }
      let at = CLLocationCoordinate2D(latitude: pin.latitude, longitude: pin.longitude)
      if let pinMark {
        pinMark.coordinate = at
      } else {
        let mark = MLNPointAnnotation()
        mark.coordinate = at
        pinMark = mark
        map.addAnnotation(mark)
      }
    }

    // MARK: delegate

    func mapView(_ map: MLNMapView, regionDidChangeAnimated animated: Bool) {
      if isInsetting { return }
      let b = map.visibleCoordinateBounds
      let bounds = MapBounds(south: b.sw.latitude, west: b.sw.longitude, north: b.ne.latitude, east: b.ne.longitude)
      canvas?.onRest(wrapped(bounds), map.zoomLevel)
    }

    func mapView(_ map: MLNMapView, didFinishLoading style: MLNStyle) {
      canvas?.onCredits(MapCredit.of(style.sources.flatMap { ($0 as? MLNTileSource)?.attributionInfos ?? [] }))
      canvas?.onStyle(true)
    }

    func mapViewDidFailLoadingMap(_ map: MLNMapView, withError error: any Error) { canvas?.onStyle(false) }

    func mapView(_ map: MLNMapView, viewFor annotation: any MLNAnnotation) -> MLNAnnotationView? {
      guard let mark = annotation as? ClusterMark else { return nil }
      let view = (map.dequeueReusableAnnotationView(withIdentifier: ClusterView.reuse) as? ClusterView) ?? ClusterView()
      view.show(mark, strings: strings)
      let asset = mark.marker.asset
      if let image = pictures[asset] {
        view.picture.image = image
      } else if let canvas {
        let px = Int(ClusterView.side * map.traitCollection.displayScale)
        view.loading = Task { [weak self, weak view] in
          guard let image = await canvas.picture(asset, px), !Task.isCancelled else { return }
          let ui = UIImage(cgImage: image)
          self?.keep(ui, asset)
          if view?.mark?.marker.asset == asset { view?.picture.image = ui }
        }
      }
      return view
    }

    private func keep(_ image: UIImage, _ asset: RemoteId) {
      pictures[asset] = image
      order.append(asset)
      if order.count > Self.mostPictures { pictures[order.removeFirst()] = nil }
    }

    func mapView(_ map: MLNMapView, didSelect annotation: any MLNAnnotation) {
      map.deselectAnnotation(annotation, animated: false)
      guard let mark = annotation as? ClusterMark else { return }
      canvas?.onTap?(mark.cluster)
    }

    func mapView(_ map: MLNMapView, annotationCanShowCallout annotation: any MLNAnnotation) -> Bool { false }

    // MARK: choosing a place

    @objc func picked(_ tap: UITapGestureRecognizer) {
      guard let map = tap.view as? MLNMapView, tap.state == .ended else { return }
      let at = map.convert(tap.location(in: map), toCoordinateFrom: map)
      canvas?.onPick?(Coordinate(latitude: at.latitude, longitude: wrappedLongitude(at.longitude)))
    }

    func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }
  }
}

/// Longitudes past 180 come back around, so that what is shown is a place.
private func wrappedLongitude(_ x: Double) -> Double {
  guard x.isFinite else { return 0 }
  if x >= -180, x <= 180 { return x }
  return (((x + 180).truncatingRemainder(dividingBy: 360)) + 360).truncatingRemainder(dividingBy: 360) - 180
}

/// What a map shows, whose longitudes go past 180 and whose width may be more than once around (`GeoBounds.shown`).
private func wrapped(_ b: MapBounds) -> MapBounds {
  let south = min(max(b.south, -90), 90), north = min(max(b.north, -90), 90)
  if b.east - b.west >= 360 { return MapBounds(south: south, west: -180, north: north, east: 180) }
  return MapBounds(south: south, west: wrappedLongitude(b.west), north: north, east: wrappedLongitude(b.east))
}

final class ClusterMark: MLNPointAnnotation {
  let cluster: MapCluster
  let marker: MapMarker

  init(_ cluster: MapCluster, _ marker: MapMarker) {
    self.cluster = cluster
    self.marker = marker
    super.init()
    coordinate = CLLocationCoordinate2D(latitude: cluster.at.latitude, longitude: cluster.at.longitude)
  }

  required init?(coder: NSCoder) { nil }
}

/// A map whose logo and credits stay where they are while the bars below fold and unfold: MapLibre places them by the view's
/// safe area, whose bottom is the bars' room; the map's own bottom inset (the panel's) keeps them clear instead.
final class StillMapView: MLNMapView {
  override var safeAreaInsets: UIEdgeInsets {
    var insets = super.safeAreaInsets
    insets.bottom = 0
    return insets
  }
}

/// The newest photo of a cluster, with how many there are.
final class ClusterView: MLNAnnotationView {
  static let reuse = "cluster"
  static let side: CGFloat = 52
  let picture = UIImageView()
  private let badge = UILabel()
  var loading: Task<Void, Never>?
  private(set) var mark: ClusterMark?

  init() {
    super.init(reuseIdentifier: Self.reuse)
    frame = CGRect(x: 0, y: 0, width: Self.side, height: Self.side)
    picture.frame = bounds
    picture.contentMode = .scaleAspectFill
    picture.clipsToBounds = true
    picture.layer.cornerRadius = Corner.small
    picture.layer.borderWidth = 2
    picture.layer.borderColor = UIColor.white.cgColor
    picture.backgroundColor = .secondarySystemFill
    addSubview(picture)
    // Grows with the text size, but stays a badge on a 52 point picture.
    badge.font = UIFontMetrics(forTextStyle: .caption2).scaledFont(for: .systemFont(ofSize: 11, weight: .semibold), maximumPointSize: 15)
    badge.adjustsFontForContentSizeCategory = true
    badge.textColor = .white
    badge.backgroundColor = .tintColor
    badge.textAlignment = .center
    badge.layer.cornerRadius = 9
    badge.clipsToBounds = true
    addSubview(badge)
    layer.shadowColor = UIColor.black.cgColor
    layer.shadowOpacity = 0.25
    layer.shadowRadius = 3
    layer.shadowOffset = CGSize(width: 0, height: 1)
    isAccessibilityElement = true
    accessibilityTraits = .button
  }

  required init?(coder: NSCoder) { nil }

  /// Where it is drawn. The frame MapLibre reports for a marker sits above it by the room over the map (the bar's), so that
  /// Voice Control, Switch Control and a test's touch landed on the map instead.
  override var accessibilityFrame: CGRect {
    get { UIAccessibility.convertToScreenCoordinates(bounds, in: self) }
    set {}
  }

  override func prepareForReuse() {
    super.prepareForReuse()
    loading?.cancel()
    loading = nil
    picture.image = nil
    mark = nil
  }

  func show(_ mark: ClusterMark, strings: Strings) {
    self.mark = mark
    let count = mark.cluster.count
    badge.isHidden = count < 2
    badge.text = count.formatted()
    badge.sizeToFit()
    let width = max(18, badge.bounds.width + 10)
    // On the trailing corner, as the system's badges, so mirrored from right to left.
    let leading = effectiveUserInterfaceLayoutDirection == .rightToLeft
    badge.frame = CGRect(x: leading ? -6 : Self.side - width + 6, y: -6, width: width, height: 18)
    let m = mark.marker
    let place = m.city.map { city in
      m.country.map { strings(S.map_marker_for_image, ["city": .text(city), "country": .text($0)]) } ?? city
    } ?? strings(S.map_marker_with_image)
    accessibilityLabel = count > 1 ? place + ", " + strings(S.items_count, ["count": .number(count)]) : place
  }
}
#endif
#endif
