package cn.yingye.scan;

import static android.hardware.camera2.CameraCharacteristics.*;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.util.Size;
import android.util.SizeF;
import java.io.*;
import java.nio.ByteBuffer;

/** Capability-based choices, in camera sensor coordinates. */
final class CameraProfile {
  static boolean has(int[] options, int item) {
    if (options != null) for (int value : options) if (value == item) return true;
    return false;
  }

  static int preferred(int[] options, int... order) {
    for (int value : order) if (has(options, value)) return value;
    return options != null && options.length > 0 ? options[0] : -1;
  }

  static double rank(String id, CameraCharacteristics c) {
    Integer side = c.get(LENS_FACING);
    if (side == null || side != LENS_FACING_BACK) return Double.NEGATIVE_INFINITY;
    StreamConfigurationMap sm = c.get(SCALER_STREAM_CONFIGURATION_MAP);
    if (sm == null
        || sm.getOutputSizes(SurfaceTexture.class) == null
        || sm.getOutputSizes(ImageFormat.YUV_420_888) == null) return Double.NEGATIVE_INFINITY;
    int[] modes = c.get(CONTROL_AF_AVAILABLE_MODES);
    double score =
        has(modes, CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            ? 6
            : has(modes, CONTROL_AF_MODE_AUTO) ? 4 : 0;
    if (has(
        c.get(REQUEST_AVAILABLE_CAPABILITIES), REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE))
      score += 10;
    Size[] jpeg = sm.getOutputSizes(ImageFormat.JPEG);
    long area = 0;
    if (jpeg != null)
      for (Size s : jpeg) area = Math.max(area, (long) s.getWidth() * s.getHeight());
    score += Math.min(4., area / 3_000_000.);
    if (area == 0) score -= 10;
    if ("0".equals(id)) score += 2;
    SizeF sensor = c.get(SENSOR_INFO_PHYSICAL_SIZE);
    float[] focal = c.get(LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
    if (sensor != null
        && sensor.getWidth() > 0
        && focal != null
        && focal.length > 0
        && focal[0] > 0) {
      double mm = 36. * focal[0] / sensor.getWidth();
      score -= Math.min(6, 5 * Math.abs(Math.log(mm / 26)));
    }
    return score;
  }

  // Prefer common crops across JPEG, viewfinder and analysis. Bound both
  // axes so a 48 MP sensor mode cannot win on aspect ratio alone.
  static Size choose(Size[] sizes, int target, double ratio, long pixels) {
    if (sizes == null || sizes.length == 0) throw new IllegalArgumentException("无可用分辨率");
    double bestScore = Double.MAX_VALUE;
    Size best = null;
    for (Size s : sizes) {
      int w = s.getWidth(), h = s.getHeight();
      if (w <= 0 || h <= 0) continue;
      double metric =
          Math.abs(Math.log(w / (double) h / ratio)) * 4.8
              + Math.abs(Math.log(Math.max(w, h) / (double) target));
      if ((long) w * h > pixels) metric += 8 + 3 * Math.log(w * (double) h / pixels);
      if (metric < bestScore) {
        bestScore = metric;
        best = s;
      }
    }
    if (best == null) throw new IllegalArgumentException("没有有效相机尺寸");
    return best;
  }

  private static double horizontalScale(double from, double to, double full) {
    return Math.min(1, from / full) / Math.min(1, to / full);
  }

  private static double verticalScale(double from, double to, double full) {
    return Math.min(1, full / from) / Math.min(1, full / to);
  }

  // Check before clamping. A point at the edge of a 4:3 analysis buffer
  // may be outside the 16:9 output on a different camera.
  static boolean fits(Quad q, double from, double to, double full) {
    if (q == null) return false;
    if (Math.abs(from - to) < .001) return true;
    double sx = horizontalScale(from, to, full), sy = verticalScale(from, to, full);
    for (int i = 0; i < 4; i++)
      if (Math.abs(q.x(i) - .5) * sx > .5 || Math.abs(q.y(i) - .5) * sy > .5) return false;
    return true;
  }

  // The HAL uses a centered crop when stream and sensor proportions differ.
  // Map a normalized preview rectangle into the full-resolution output.
  static Quad map(Quad q, double from, double to, double full) {
    if (q == null || Math.abs(from - to) < .001) return q;
    double[] p = q.p.clone();
    double sx = horizontalScale(from, to, full), sy = verticalScale(from, to, full);
    for (int k = 0; k < 8; k += 2) {
      p[k] = Math.max(0, Math.min(1, .5 + (p[k] - .5) * sx));
      p[k + 1] = Math.max(0, Math.min(1, .5 + (p[k + 1] - .5) * sy));
    }
    return new Quad(p);
  }

  static double aspect(Size s, int rotation) {
    return rotation % 180 == 0
        ? s.getWidth() / (double) s.getHeight()
        : s.getHeight() / (double) s.getWidth();
  }

  // Copy only the chosen frame. Both planar and interleaved vendor buffers
  // can have row padding and a non-zero starting position.
  static void plane(
      ByteBuffer src,
      int rowStride,
      int step,
      int width,
      int height,
      byte[] dst,
      int start,
      int stride) {
    int offset = src.position();
    for (int row = 0; row < height; row++) {
      int base = offset + rowStride * row;
      if (step == 1 && stride == 1) {
        src.position(base);
        src.get(dst, start, width);
        start += width;
      } else
        for (int col = 0; col < width; col++) {
          dst[start] = src.get(base + col * step);
          start += stride;
        }
    }
  }

  static byte[] encode(Image frame, int quality) throws IOException {
    int w = frame.getWidth(), h = frame.getHeight();
    int size = w * h;
    byte[] data = new byte[size + size / 2];
    for (int i = 0; i < 3; i++) {
      Image.Plane p = frame.getPlanes()[i];
      int sub = i == 0 ? 1 : 2;
      plane(
          p.getBuffer().duplicate(),
          p.getRowStride(),
          p.getPixelStride(),
          w / sub,
          h / sub,
          data,
          i == 0 ? 0 : size + (2 - i),
          sub);
    }
    android.graphics.YuvImage output =
        new android.graphics.YuvImage(data, ImageFormat.NV21, w, h, null);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream(size / 3);
    if (!output.compressToJpeg(new Rect(0, 0, w, h), quality, bytes))
      throw new IOException("无法编码图像");
    return bytes.toByteArray();
  }
}
