#if canImport(UIKit)
import CoreModel
import CoreAPI
import Metal
import MetalKit
import Observation
import UIKit
import UIMotion

/// One photo's scene, laid over it by the viewer (38.1). Hidden until the switch asks for this photo; then the preview and its
/// depth map are drawn by one fragment shader that follows the tilt. It takes no touch, so swiping, tapping and pulling go on
/// as before. Nothing it draws is kept on the device.
@MainActor public final class SpatialSceneView: UIView, MTKViewDelegate {
  private let model: SpatialScenes
  private let row: ViewerRow
  private let id: RemoteId
  private var metal: MTKView?
  private var renderer: SpatialRenderer?
  private var loading: Task<Void, Never>?
  private var tilt = SpatialTilt()
  private var pose = SpatialPose()
  private var started = 0.0
  private var reduced: Bool { UIAccessibility.isReduceMotionEnabled }

  public init?(_ model: SpatialScenes, row: ViewerRow) {
    guard let id = row.ref.remote, !row.isVideo else { return nil }
    self.model = model
    self.row = row
    self.id = id
    super.init(frame: .zero)
    isUserInteractionEnabled = false
    isAccessibilityElement = false
    accessibilityElementsHidden = true
    backgroundColor = .black
    isHidden = true
    follow()
    NotificationCenter.default.addObserver(
      self, selector: #selector(reduceMotionChanged), name: UIAccessibility.reduceMotionStatusDidChangeNotification, object: nil)
  }

  required init?(coder: NSCoder) { nil }

  isolated deinit {
    loading?.cancel()
    TiltSensor.shared.stop(self)
  }

  private func follow() {
    withObservationTracking {
      _ = model.showing
    } onChange: { [weak self] in
      Task { @MainActor [weak self] in
        self?.follow()
        self?.update()
      }
    }
    update()
  }

  @objc private func reduceMotionChanged() { if reduced { model.stop() } }

  public override func didMoveToWindow() {
    super.didMoveToWindow()
    update()
  }

  private var wanted: Bool { model.showing == id && window != nil }

  private func update() {
    if wanted { show() } else { hide() }
  }

  private func show() {
    guard renderer == nil, loading == nil else { return }
    let model = model, row = row, id = id
    loading = Task { [weak self] in
      let source = await model.source(row)
      guard let self, !Task.isCancelled else { return }
      loading = nil
      guard wanted else { return }
      guard let source, let made = SpatialRenderer(source) else { return model.failed(id) }
      begin(made)
    }
  }

  private func begin(_ made: SpatialRenderer) {
    renderer = made
    let v = MTKView(frame: bounds, device: made.device)
    v.colorPixelFormat = .bgra8Unorm
    v.framebufferOnly = true
    v.isOpaque = true
    v.clearColor = MTLClearColor(red: 0, green: 0, blue: 0, alpha: 1)
    v.preferredFramesPerSecond = SpatialMotion.frames
    v.autoresizingMask = [.flexibleWidth, .flexibleHeight]
    v.isUserInteractionEnabled = false
    v.delegate = self
    addSubview(v)
    metal = v
    tilt.reset()
    pose = SpatialPose()
    started = CACurrentMediaTime()
    TiltSensor.shared.start(self) { [weak self] x, y, z in self?.tilted(x, y, z) }
    isHidden = false
    layer.add(LayerMotion.fade(from: 0, Motion.quick), forKey: "in")
  }

  private func hide() {
    loading?.cancel()
    loading = nil
    TiltSensor.shared.stop(self)
    metal?.delegate = nil
    metal?.removeFromSuperview()
    metal = nil
    renderer = nil
    isHidden = true
  }

  private func tilted(_ x: Double, _ y: Double, _ z: Double) {
    guard !reduced else { return }
    let holding: SpatialTilt.Holding =
      switch window?.windowScene?.effectiveGeometry.interfaceOrientation {
      case .portraitUpsideDown: .upsideDown
      case .landscapeLeft: .landscapeLeft
      case .landscapeRight: .landscapeRight
      default: .portrait
      }
    pose.tilted(tilt.update(gravity: (x, y, z), holding: holding))
  }

  // MARK: drawing

  public nonisolated func mtkView(_ view: MTKView, drawableSizeWillChange size: CGSize) {}

  public nonisolated func draw(in view: MTKView) {
    MainActor.assumeIsolated {
      guard let renderer, view === metal else { return }
      _ = pose.step(to: CACurrentMediaTime() - started, reduced: reduced)
      renderer.draw(in: view, at: pose.position)
    }
  }
}

/// The preview and the depth map on the GPU, and the shader that marches through them.
@MainActor final class SpatialRenderer {
  let device: any MTLDevice
  private let queue: any MTLCommandQueue
  private let pipeline: any MTLRenderPipelineState
  private let image: any MTLTexture
  private let depth: any MTLTexture
  private let focus: Float

  init?(_ source: SpatialSource) {
    guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue(),
      let library = try? device.makeLibrary(source: SpatialShader.source, options: nil),
      let vertex = library.makeFunction(name: "spatial_vertex"), let fragment = library.makeFunction(name: "spatial_fragment")
    else { return nil }
    let describe = MTLRenderPipelineDescriptor()
    describe.vertexFunction = vertex
    describe.fragmentFunction = fragment
    describe.colorAttachments[0].pixelFormat = .bgra8Unorm
    guard let pipeline = try? device.makeRenderPipelineState(descriptor: describe),
      let image = Self.texture(device, .rgba8Unorm, source.pixels, source.imageWidth, source.imageHeight, perPixel: 4),
      let depth = Self.texture(device, .r8Unorm, source.depth, source.width, source.height, perPixel: 1)
    else { return nil }
    self.device = device
    self.queue = queue
    self.pipeline = pipeline
    self.image = image
    self.depth = depth
    focus = Float(source.focus)
  }

  private static func texture(
    _ device: any MTLDevice, _ format: MTLPixelFormat, _ bytes: [UInt8], _ w: Int, _ h: Int, perPixel: Int
  ) -> (any MTLTexture)? {
    guard bytes.count == w * h * perPixel else { return nil }
    let d = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: format, width: w, height: h, mipmapped: false)
    d.usage = .shaderRead
    guard let t = device.makeTexture(descriptor: d) else { return nil }
    bytes.withUnsafeBytes { b in
      if let base = b.baseAddress { t.replace(region: MTLRegionMake2D(0, 0, w, h), mipmapLevel: 0, withBytes: base, bytesPerRow: w * perPixel) }
    }
    return t
  }

  func draw(in view: MTKView, at p: (x: Double, y: Double)) {
    guard let pass = view.currentRenderPassDescriptor, let drawable = view.currentDrawable,
      let buffer = queue.makeCommandBuffer(), let encoder = buffer.makeRenderCommandEncoder(descriptor: pass)
    else { return }
    let size = view.drawableSize
    let aspect = size.height > 0 ? Double(size.width / size.height) : 1
    var u = SIMD4<Float>(
      Float(p.x * SpatialMotion.amplitude), Float(p.y * SpatialMotion.amplitude * aspect), focus,
      Float(SpatialMotion.zoom(focus: Double(focus))))
    encoder.setRenderPipelineState(pipeline)
    encoder.setFragmentBytes(&u, length: MemoryLayout<SIMD4<Float>>.stride, index: 0)
    encoder.setFragmentTexture(image, index: 0)
    encoder.setFragmentTexture(depth, index: 1)
    encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    encoder.endEncoding()
    buffer.present(drawable)
    buffer.commit()
  }
}
#endif
