/// The web viewer's fragment shader (`SpatialSceneViewer.svelte`, Flutter's `spatial_scene.frag`) in Metal, compiled when a
/// scene first shows. Each pixel marches from the nearest depth back and takes the first surface its ray meets, so the subject
/// covers the background as the view moves (screen-space parallax occlusion mapping).
enum SpatialShader {
  /// The fragment's bytes are `SIMD4<Float>`: the offset (x, y), the still plane and the zoom.
  static let source = """
    #include <metal_stdlib>
    using namespace metal;

    struct Out {
      float4 position [[position]];
      float2 uv;
    };

    struct Look {
      float2 offset;
      float focus;
      float zoom;
    };

    // One triangle over the whole view; uv runs from the top left, as the pictures do.
    vertex Out spatial_vertex(uint id [[vertex_id]]) {
      float2 p = float2((id << 1) & 2, id & 2);
      Out o;
      o.position = float4(p * 2.0 - 1.0, 0.0, 1.0);
      o.uv = float2(p.x, 1.0 - p.y);
      return o;
    }

    constant int STEPS = 40;

    fragment float4 spatial_fragment(Out in [[stage_in]], constant Look& look [[buffer(0)]],
                                     texture2d<float> image [[texture(0)]], texture2d<float> depth [[texture(1)]]) {
      constexpr sampler s(address::clamp_to_edge, filter::linear);
      float2 base = (in.uv - 0.5) / look.zoom + 0.5;
      float layer = 1.0 / float(STEPS);
      float2 previousUv = base - look.offset * (1.0 - look.focus);
      float previousGap = depth.sample(s, clamp(previousUv, 0.0, 1.0)).r - 1.0;
      float2 uv = previousUv;
      for (int i = 1; i <= STEPS; i++) {
        float z = 1.0 - float(i) * layer;
        uv = base - look.offset * (z - look.focus);
        float gap = depth.sample(s, clamp(uv, 0.0, 1.0)).r - z;
        if (gap >= 0.0) {
          uv = mix(previousUv, uv, previousGap / (previousGap - gap));
          break;
        }
        previousUv = uv;
        previousGap = gap;
      }
      return image.sample(s, clamp(uv, 0.0, 1.0));
    }
    """
}
