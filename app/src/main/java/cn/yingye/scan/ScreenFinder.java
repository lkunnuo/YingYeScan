package cn.yingye.scan;

import java.util.*;
import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;

// One instance per analysis thread. Thresholds catch bright displays, edges catch dark ones.
final class ScreenFinder implements AutoCloseable {
  private final Mat blur = new Mat(), mask = new Mat(), hierarchy = new Mat();
  private final Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(5, 5));
  private final MatOfPoint2f poly = new MatOfPoint2f(), approx = new MatOfPoint2f();
  private final MatOfInt hull = new MatOfInt();
  private final List<MatOfPoint> contours = new ArrayList<>();
  private byte[] gray;
  private int w, h;
  private double best;
  private Quad winner;
  private boolean phone;
  private double target;
  private Quad prior;
  private int pass;

  static double clamp(double d) {
    return Math.max(0, Math.min(1, d));
  }

  Quad find(Mat frame, boolean isPhone, Quad hint) {
    return find(frame, isPhone, hint, Quad.PHONE);
  }

  Quad find(Mat frame, boolean isPhone, Quad hint, double ratio) {
    phone = isPhone;
    target = phone ? Formats.validate(ratio) : .707;
    prior = hint;
    w = frame.cols();
    h = frame.rows();
    if (gray == null || gray.length != w * h) gray = new byte[w * h];
    Imgproc.GaussianBlur(frame, blur, new Size(5, 5), 1.15);
    blur.get(0, 0, gray);
    best = 0;
    winner = null;
    double otsu =
        Imgproc.threshold(blur, mask, 0, 255, Imgproc.THRESH_BINARY | Imgproc.THRESH_OTSU);
    pass = 0;
    scan();
    if (best < .82) {
      pass = 1;
      Imgproc.Canny(blur, mask, 26, 79);
      Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel);
      scan();
    }
    if (best < .67) {
      pass = 2;
      Imgproc.threshold(
          blur, mask, Math.min(225, Math.max(otsu + 24, 154)), 255, Imgproc.THRESH_BINARY);
      scan();
    }
    if (winner == null || best < .445) return null;
    return refine(winner);
  }

  private void scan() {
    Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE);
    int tried = 0;
    try {
      for (int k = contours.size() - 1; k >= 0 && tried < 24; k--) {
        MatOfPoint contour = contours.get(k);
        if (contour.rows() < 4) continue;
        double area = Math.abs(Imgproc.contourArea(contour)) / (w * h);
        if (area < .064 || area > .975) continue;
        tried++;
        Imgproc.convexHull(contour, hull);
        int[] idx = hull.toArray();
        Point[] pa = contour.toArray(), hp = new Point[idx.length];
        for (int i = 0; i < idx.length; i++) hp[i] = pa[idx[i]];
        poly.fromArray(hp);
        double len = Imgproc.arcLength(poly, true);
        for (double eps : EPS) {
          Imgproc.approxPolyDP(poly, approx, len * eps, true);
          if (approx.rows() < 4) break;
          if (approx.rows() == 4) {
            score(Quad.ordered(approx.toArray(), w, h), area);
            break;
          }
        }
      }
    } finally {
      for (Mat c : contours) c.release();
      contours.clear();
    }
  }

  private static final double[] EPS = {.012, .020, .032, .047};

  private void score(Quad q, double contourArea) {
    if (!q.valid()) return;
    double area = q.area(), solidity = contourArea / area;
    if (area < .06 || solidity < .66 || solidity > 1.29) return;
    double[] l = new double[4];
    int borders = 0;
    for (int i = 0; i < 4; i++) {
      if (q.x(i) < .004 || q.x(i) > .996 || q.y(i) < .004 || q.y(i) > .996) borders++;
      l[i] = q.length(i, w, h);
      if (l[i] < .095 * Math.min(w, h)) return;
    }
    if (borders >= 2) return;
    for (int i = 0; i < 4; i++) {
      double dot =
          (q.x(i + 1) - q.x(i)) * (q.x(i + 2) - q.x(i + 1)) * w * w
              + (q.y(i + 1) - q.y(i)) * (q.y(i + 2) - q.y(i + 1)) * h * h;
      if (Math.abs(dot / (l[i] * l[(i + 1) % 4])) > .83) return;
    }
    if (Math.min(l[0], l[2]) / Math.max(l[0], l[2]) < .36
        || Math.min(l[1], l[3]) / Math.max(l[1], l[3]) < .36) return;
    double ratio = Math.sqrt(l[0] * l[2] / (l[1] * l[3]));

    if (ratio > 1) {
      ratio = 1 / ratio;
    }
    if (phone && (ratio < Math.min(.236, target * .60) || ratio > Math.max(.72, target * 1.46)))
      return;
    if (!phone && ratio < .205) return;
    double fit = Math.exp(-Math.abs(Math.log(ratio / target)) * (phone ? 1.65 : .7));
    double center = clamp(1 - Math.hypot(q.cx() - .5, q.cy() - .5) * 2);
    // Require sustained contrast along the actual sides, not just the bounding box.
    double contrast = 0, signed = 0;
    int weak = 0;
    for (int i = 0; i < 4; i++) {
      double dx = (q.x(i + 1) - q.x(i)) * w, dy = (q.y(i + 1) - q.y(i)) * h;
      double nx = -dy / l[i], ny = dx / l[i];
      double strength = 0;
      for (int j = 2; j < 15; j++) {
        double x = q.x(i) * (w - 1) + dx * j / 16, y = q.y(i) * (h - 1) + dy * j / 16;
        double range = Math.max(4, Math.min(w, h) * .018);
        double c = pix(x + nx * range, y + ny * range) - pix(x - nx * range, y - ny * range);
        strength += clamp(Math.abs(c) / 48) / 13;
        signed += clamp(c / 85) / 52;
      }
      contrast += strength / 4;
      if (strength < .24) weak++;
    }
    if (weak >= 3 || contrast < .16) return;
    double s =
        fit * .23
            + center * .105
            + clamp(area / .45) * .24
            + contrast * .21
            + signed * .10
            + clamp(1 - Math.abs(1 - solidity) * 3) * .115
            + (prior != null ? .08 * clamp(1 - q.diff(prior) / .09) : 0);
    if (phone && ratio > target + .145) s -= 1.55 * (ratio - target - .145);
    if (s > best) {
      best = s;
      winner = q;
    }
  }

  int pix(double x, double y) {
    int i = Math.max(0, Math.min(w - 1, (int) (x + .5))),
        j = Math.max(0, Math.min(h - 1, (int) (y + .5)));
    return gray[j * w + i] & 255;
  }

  // Sample normal gradients in the middle of each side, exclude rounded corners.
  // Robust line fit then intersection recovers the theoretical square corners.
  private Quad refine(Quad q) {
    double[][] lines = new double[4][3];
    for (int i = 0; i < 4; i++) {
      double x = q.x(i) * (w - 1), y = q.y(i) * (h - 1);
      double dx = q.x(i + 1) * (w - 1) - x, dy = q.y(i + 1) * (h - 1) - y;
      double len = Math.hypot(dx, dy), nx = -dy / len, ny = dx / len;
      int span = (int) Math.max(7, Math.min(w, h) * .075);
      // Look for both the illuminated inner rim and the outer edge. A line must
      // have support across most of the side. Text strokes alone cannot win.
      int N = 25, stride = span * 2 + 1;
      int[] offsets = new int[N * 4], samples = new int[stride + 4];
      double[] weights = new double[N * 4];
      for (int j = 0; j < N; j++) {
        double t = .17 + j * .66 / (N - 1), u = x + t * dx, v = y + t * dy;
        for (int k = 0; k < stride + 4; k++)
          samples[k] = pix(u + (k - span - 2) * nx, v + (k - span - 2) * ny);
        int prev = 0;
        for (int k = 1; k < stride - 1; k++) {
          int g = samples[k + 4] - samples[k], mag = Math.abs(g);
          if (mag < 8 || mag < prev || mag <= Math.abs(samples[k + 5] - samples[k + 1])) {
            prev = mag;
            continue;
          }
          prev = mag;
          double val = (.53 + .47 * Math.min(1, mag / 70.0)) / (1 + .6 * Math.abs(k - span) / span);
          if (g < 0 && phone) val *= .42;
          if (g > 0 && samples[k] < 50 && phone) val *= 1.32;
          for (int m = j * 4; m < j * 4 + 4; m++) {
            if (val > weights[m]) {
              for (int z = j * 4 + 3; z > m; z--) {
                weights[z] = weights[z - 1];
                offsets[z] = offsets[z - 1];
              }
              weights[m] = val;
              offsets[m] = k - span;
              break;
            }
          }
        }
      }
      double a = 0, b = 0, consensus = 0;
      for (int l = 0; l < 7; l += 2)
        for (int r = N - 1; r >= N - 7; r -= 2) {
          for (int m = l * 4; m < l * 4 + 3 && weights[m] > 0; m++)
            for (int n = r * 4; n < r * 4 + 3 && weights[n] > 0; n++) {
              double slope = (offsets[n] - offsets[m]) / (double) (r - l);
              if (Math.abs(slope) > .35 * len * .66 / (N - 1)) continue;
              double start = offsets[m] - l * slope, score = 0;
              for (int j = 0; j < N; j++) {
                double y0 = start + j * slope, value = 0;
                for (int e = j * 4; e < j * 4 + 4 && weights[e] > 0; e++) {
                  double d = Math.abs(y0 - offsets[e]);
                  if (d < 2.45) value = Math.max(value, weights[e] * (1 - .28 * d));
                }
                score += value;
              }
              if (score > consensus) {
                a = start;
                b = slope;
                consensus = score;
              }
            }
        }
      if (consensus < 4) {
        a = 0;
        b = 0;
      } else {
        for (int iter = 0; iter < 2; iter++) {
          double n = 0, s = 0, t = 0, ss = 0, st = 0;
          for (int j = 0; j < N; j++) {
            for (int m = j * 4; m < j * 4 + 4 && weights[m] > 0; m++) {
              double v = offsets[m];
              if (Math.abs(v - a - j * b) > 2.1) continue;
              n++;
              s += j;
              t += v;
              ss += j * j;
              st += j * v;
              break;
            }
          }
          if (n < 8 || n * ss - s * s < 1) break;
          b = (n * st - s * t) / (n * ss - s * s);
          a = (t - s * b) / n;
        }
        b *= (N - 1) / .66;
        a -= b * .17;
      }
      if (Math.abs(a) > span * 1.33 || Math.abs(a + b) > span * 1.33) {
        a = 0;
        b = 0;
      }
      double A = -(dy + b * ny), B = dx + b * nx;
      lines[i] = new double[] {A, B, A * (x + a * nx) + B * (y + a * ny)};
    }
    double[] pts = new double[8];
    for (int i = 0; i < 4; i++) {
      double[] a = lines[(i + 3) % 4], b = lines[i];
      double det = a[0] * b[1] - a[1] * b[0];
      if (Math.abs(det) < 1) return q;
      pts[i * 2] = clamp((a[2] * b[1] - a[1] * b[2]) / det / (w - 1));
      pts[i * 2 + 1] = clamp((a[0] * b[2] - a[2] * b[0]) / det / (h - 1));
    }
    Quad out = new Quad(pts);
    return out.valid() && out.diff(q) < .102 ? out : q;
  }

  public void close() {
    for (Mat m : new Mat[] {blur, mask, hierarchy, kernel, poly, approx, hull}) m.release();
  }
}
