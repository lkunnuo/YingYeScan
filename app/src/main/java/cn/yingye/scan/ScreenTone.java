package cn.yingye.scan;

import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;

/**
 * Tint correction and mild contrast recovery for light text displays only. A small preview
 * qualifies the image. A lookup table keeps the full-size pass bounded on low-memory devices. No
 * new symbols or strokes are inferred.
 */
final class ScreenTone {
  private ScreenTone() {}

  static byte[] table(Mat bgr) {
    if (bgr.cols() < 240 || bgr.rows() < 240) return null;
    Mat sample = new Mat();
    try {
      int w = 83, h = 131;
      Imgproc.resize(bgr, sample, new Size(w, h), 0, 0, Imgproc.INTER_LINEAR);
      Imgproc.cvtColor(sample, sample, Imgproc.COLOR_BGR2YCrCb);
      byte[] pixels = new byte[w * h * 3];
      sample.get(0, 0, pixels);
      int paper = 0, ink = 0, mid = 0;
      int[] hist = new int[256];
      for (int i = 0; i < pixels.length; i += 3) {
        int y = pixels[i] & 255;
        if (Math.abs((pixels[i + 1] & 255) - 128) > 20
            || Math.abs((pixels[i + 2] & 255) - 128) > 20) continue;
        if (y >= 115) {
          paper++;
          hist[y]++;
        }
        if (y < 100) ink++;
      }
      if (paper < w * h * .63 || ink < w * h * .0025) return null;
      int acc = 0;
      while (mid < 255 && (acc += hist[mid]) < paper * .55) mid++;
      if (mid < 128) return null;
      byte[] lut = new byte[256 * 3];
      double lift = Math.min(26, Math.max(0, (218 - mid) * .54));
      for (int i = 0; i < 256; i++) {
        // Smooth the rise over text-edge greys. Leave black and white fixed.
        double gain = Math.min(1, Math.min(Math.max(0, (i - 46) / 110.), (255 - i) / 52.));
        lut[3 * i] = (byte) Math.min(255, Math.round(i + lift * gain));
        // Reduce weak colour beats. Saturated controls keep their chroma.
        int delta = i - 128;
        double weight = Math.max(0, Math.min(1, (25 - Math.abs(delta)) / 15.));
        lut[3 * i + 1] = lut[3 * i + 2] = (byte) (128 + Math.round(delta * (1 - .79 * weight)));
      }
      return lut;
    } finally {
      sample.release();
    }
  }

  static void apply(Mat ycc, byte[] lut) {
    Mat t = new Mat(1, 256, CvType.CV_8UC3);
    try {
      t.put(0, 0, lut);
      Core.LUT(ycc, t, ycc);
    } finally {
      t.release();
    }
  }
}
