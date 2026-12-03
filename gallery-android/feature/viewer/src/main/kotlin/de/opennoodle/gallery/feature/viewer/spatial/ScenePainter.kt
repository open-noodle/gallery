package de.opennoodle.gallery.feature.viewer.spatial

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import kotlin.math.max

/** The shader needs Android 13 (AGSL); below, the photo is drawn as it is and Spatial Scene is not offered, as the web without WebGL 2. */
@get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
val drawsScenes: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/** Largest shift, as a share of the picture: small enough that the stretched background is hard to notice. */
const val AMPLITUDE = .03f

/**
 * The web's and Flutter's fragment shader (`SpatialSceneViewer.svelte`, `spatial_scene.frag`) in AGSL: each pixel marches from the
 * nearest depth back and takes the first surface its ray meets, so that the subject covers the background as the view moves
 * (screen-space parallax occlusion mapping). The same 40 steps.
 */
private const val AGSL = """
uniform shader image;
uniform shader depth;
uniform float2 imageSize;
uniform float2 depthSize;
uniform float4 rect;
uniform float2 offset;
uniform float focus;
uniform float zoom;

float depthAt(float2 uv) {
  return depth.eval(clamp(uv, 0.0, 1.0) * depthSize).r;
}

half4 main(float2 coord) {
  float2 base = ((coord - rect.xy) / rect.zw - 0.5) / zoom + 0.5;
  float layer = 1.0 / 40.0;
  float2 previousUv = base - offset * (1.0 - focus);
  float previousGap = depthAt(previousUv) - 1.0;
  float2 uv = previousUv;
  for (int i = 1; i <= 40; i++) {
    float z = 1.0 - float(i) * layer;
    float2 next = base - offset * (z - focus);
    float gap = depthAt(next) - z;
    if (gap >= 0.0) {
      uv = mix(previousUv, next, previousGap / (previousGap - gap));
      break;
    }
    previousUv = next;
    previousGap = gap;
    uv = next;
  }
  return image.eval(clamp(uv, 0.0, 1.0) * imageSize);
}
"""

/** Draws scenes; one per viewer. Allocates nothing per frame: only a new scene makes its two bitmap shaders. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class ScenePainter {
  private val shader = RuntimeShader(AGSL)
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private var image: Bitmap? = null
  private var depth: Bitmap? = null

  /** [x] and [y] are where the view is, -1 to 1; [focus] the subject's depth, 0 to 1. */
  fun draw(canvas: Canvas, image: Bitmap, depth: Bitmap, focus: Float, dst: RectF, x: Float, y: Float, alpha: Float) {
    if (image.isRecycled || depth.isRecycled || dst.width() <= 0f || dst.height() <= 0f) return
    if (image !== this.image) {
      this.image = image
      shader.setInputShader("image", BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR })
      shader.setFloatUniform("imageSize", image.width.toFloat(), image.height.toFloat())
    }
    if (depth !== this.depth) {
      this.depth = depth
      shader.setInputShader("depth", BitmapShader(depth, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR })
      shader.setFloatUniform("depthSize", depth.width.toFloat(), depth.height.toFloat())
    }
    val aspect = dst.width() / dst.height()
    shader.setFloatUniform("rect", dst.left, dst.top, dst.width(), dst.height())
    shader.setFloatUniform("offset", x * AMPLITUDE, y * AMPLITUDE * aspect)
    shader.setFloatUniform("focus", focus)
    // Just enough larger that the shifted edges never show inside the frame.
    shader.setFloatUniform("zoom", 1 + 2.2f * AMPLITUDE * max(focus, 1 - focus))
    paint.shader = shader
    paint.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
    canvas.drawRect(dst, paint)
  }

  /** Lets go of the last scene's pictures. */
  fun forget() {
    image = null
    depth = null
  }
}
