package cn.yingye.scan;

import java.util.*;
import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;
import org.opencv.imgproc.LineSegmentDetector;

/**
 * A second locator for OLED pages. A bezel can be lighter OR darker than the display. Find matching
 * segments even when corners are open or rounded.
 */
final class RimFinder implements AutoCloseable {
  private static final int LIMIT = 26;
  private final Mat scaled = new Mat(),
      segments = new Mat(),
      lifted = new Mat(),
      table = new Mat(1, 256, CvType.CV_8U);
  private int lastFloor = -1;

  private void updateTable(int blackPoint) {
    int floor = blackPoint < 16 ? 0 : 16;
    if (floor == lastFloor) return;
    lastFloor = floor;
    // Expand the near-black range in either full-range or video-range Y.
    // This lets faint bezel segments outvote brighter edges inside a photo.
    double width = floor == 0 ? 8. : 8. * 219. / 255.;
    byte[] lut = new byte[256];
    for (int i = floor; i < 256; i++)
      lut[i] = (byte) Math.round(255 * (1. - Math.exp(-(i - floor) / width)));
    table.put(0, 0, lut);
  }

  private LineSegmentDetector detector;
  private final ArrayList<Edge> horizontal = new ArrayList<>(), vertical = new ArrayList<>();
  private float[] buffer = new float[0];
  private int width, height;
  private ScreenFinder frame;
  double score;
  private Quad best;

  // An edge stores its short-axis coordinate as a function of the long axis.
  private static final class Edge {
    final double lo, hi, slope, base, length;

    Edge(double x, double y, double u, double v) {
      lo = Math.min(x, u);
      hi = Math.max(x, u);
      slope = (v - y) / (u - x);
      base = y - slope * x;
      length = Math.hypot(u - x, v - y);
    }

    double at(double t) {
      return base + t * slope;
    }

    double coverage(double a, double b) {
      double common = Math.min(b, hi) - Math.max(a, lo);
      if (common < (hi - lo) * .65 || common < (b - a) * .16) return 0;
      return common / (b - a);
    }

    // A real rim normally stops at the adjacent edge. Allow for the case and
    // localization error before penalising a line that runs past a corner.
    double overhang(double a, double b) {
      return ScreenFinder.clamp((Math.max(a - lo, hi - b) - 2) / (b - a) * 6 - .22);
    }
  }

  private static void add(ArrayList<Edge> list, Edge e) {
    int n = 0;
    while (n < list.size() && list.get(n).length >= e.length) n++;
    if (n >= LIMIT) return;
    list.add(n, e);
    if (list.size() > LIMIT) list.remove(LIMIT);
  }

  Quad locate(Mat gray, ScreenFinder owner, double ratio, boolean phone, Quad prior) {
    Quad initial = search(gray, owner, ratio, phone, prior, 320);
    double initialScore = score;
    // A sharp text baseline or a nearby desk line can complete an otherwise
    // strong candidate. Verify each side before skipping the low-light pass.
    if (initial != null && initialScore > .89 && owner.support(initial) > .89) return initial;
    updateTable(owner.blackPoint);
    Core.LUT(gray, table, lifted);
    Quad second = search(lifted, owner, ratio, phone, prior, 448);
    if (initial != null && (second == null || initialScore >= score)) {
      score = initialScore;
      return initial;
    }
    return second;
  }

  private Quad search(
      Mat gray, ScreenFinder owner, double ratio, boolean phone, Quad prior, int limit) {
    width = gray.cols() - 1;
    height = gray.rows() - 1;
    frame = owner;
    horizontal.clear();
    vertical.clear();
    best = null;
    score = 0;
    Mat image = gray;
    double scale = Math.min(1, (double) limit / Math.max(width + 1, height + 1));
    if (scale < 1) {
      Imgproc.resize(gray, scaled, new Size(), scale, scale, Imgproc.INTER_AREA);
      image = scaled;
    }
    if (detector == null) detector = Imgproc.createLineSegmentDetector(Imgproc.LSD_REFINE_NONE);
    detector.detect(image, segments);
    int n = segments.rows() * 4;
    if (n < 16) return null;
    if (buffer.length < n) buffer = new float[n];
    segments.get(0, 0, buffer);
    double min = Math.min(width, height) * .092;
    for (int i = 0; i < n; i += 4) {
      double x = buffer[i] / scale,
          y = buffer[i + 1] / scale,
          u = buffer[i + 2] / scale,
          v = buffer[i + 3] / scale;
      if (Math.abs(x - u) < min && Math.abs(y - v) < min) continue;
      if (Math.abs(x - u) > .999 * Math.abs(y - v)) add(horizontal, new Edge(x, y, u, v));
      else add(vertical, new Edge(y, x, v, u));
    }
    double mx = width * .5, my = height * .5;
    double span = Math.min(width, height) * .155;
    for (Edge l : vertical)
      for (Edge r : vertical) {
        double dx = r.at(my) - l.at(my);
        if (dx < span || Math.abs(r.slope - l.slope) > .65) continue;
        for (Edge t : horizontal) {
          if (t.at(mx) > height * .67 || t.length < dx * .17) continue;
          double x0 = (l.base + l.slope * t.base) / (1 - l.slope * t.slope), y0 = t.at(x0);
          double x1 = (r.base + r.slope * t.base) / (1 - r.slope * t.slope), y1 = t.at(x1);
          if (!inside(x0, y0) || !inside(x1, y1) || x1 - x0 < span * .7) continue;
          double top = t.coverage(x0, x1);
          if (top == 0) continue;
          for (Edge b : horizontal) {
            double dy = b.at(mx) - t.at(mx);
            if (dy < span || dx * dy < width * height * .064 || Math.abs(b.slope - t.slope) > .65)
              continue;
            if (l.length < dy * .17 || r.length < dy * .17 || b.length < dx * .17) continue;
            double x2 = (r.base + r.slope * b.base) / (1 - r.slope * b.slope), y2 = b.at(x2);
            double x3 = (l.base + l.slope * b.base) / (1 - l.slope * b.slope), y3 = b.at(x3);
            if (!inside(x2, y2)
                || !inside(x3, y3)
                || x2 - x3 < span * .7
                || Math.min(y3 - y0, y2 - y1) < span * .7) continue;
            double bottom = b.coverage(x3, x2),
                left = l.coverage(y0, y3),
                right = r.coverage(y1, y2);
            if (bottom == 0 || left == 0 || right == 0) continue;
            double strength = (top + bottom + left + right) * .25;
            if (strength < .32) continue;
            double spill =
                Math.max(
                    Math.max(t.overhang(x0, x1), b.overhang(x3, x2)),
                    Math.max(l.overhang(y0, y3), r.overhang(y1, y2)));
            Quad q =
                new Quad(
                    x0 / width,
                    y0 / height,
                    x1 / width,
                    y1 / height,
                    x2 / width,
                    y2 / height,
                    x3 / width,
                    y3 / height);
            if (!q.valid() || q.area() < .061) continue;
            double projected = q.planeAspect(width, height);
            double shape = Math.min(projected, 1 / projected);
            double error = Math.abs(Math.log(shape / ratio));
            if (!phone) error = Math.min(error + .115, Math.abs(Math.log(shape / Quad.PHONE)));
            if (error > .41) continue;
            double center = Math.max(0, 1 - 2.6 * Math.hypot(q.cx() - .5, q.cy() - .5));
            double merit =
                .245 * Math.min(1, strength * 1.38)
                    + .235 * Math.exp(-3 * error)
                    + .11 * center
                    + .145 * Math.min(1, q.area() / .34)
                    + .055 * Math.max(0, 1 - q.diff(prior) / .08) * (1 - spill)
                    - .15 * spill;
            if (merit + .265 < Math.max(.62, score)) continue;
            double evidence = frame.support(q);
            if (evidence < .38) continue;
            merit += .265 * evidence;
            if (merit <= score) continue;
            merit -= .23 * frame.extension(q);
            if (merit <= score) continue;
            merit -= .21 * frame.blackBand(q);
            if (merit <= score) continue;
            merit -= .10 * frame.rimMismatch(q);
            if (merit > score) {
              best = q;
              score = merit;
            }
          }
        }
      }
    return score >= .62 ? best : null;
  }

  private boolean inside(double x, double y) {
    return x > 1 && y > 1 && x < width - 1 && y < height - 1;
  }

  public void close() {
    if (detector != null) detector.clear();
    segments.release();
    scaled.release();
    table.release();
    lifted.release();
  }
}
