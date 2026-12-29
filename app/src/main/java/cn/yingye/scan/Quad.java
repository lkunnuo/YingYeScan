package cn.yingye.scan;

import java.util.Arrays;
import org.opencv.core.*;

// Clockwise corners, top left first. Normalized in the upright, uncropped preview.
final class Quad {
  final double[] p;
  // The editor uses in-bounds handles. When the measured lines meet just
  // outside the sensor, retain their intersection for the warp only.
  final Quad projection;
  static final double PHONE = 1320.0 / 2868.0;
  static final Quad FULL = new Quad(0, 0, 1, 0, 1, 1, 0, 1);
  static final Quad GUIDE = new Quad(.209, .026, .791, .026, .791, .974, .209, .974);

  Quad(double... xy) {
    this(xy, null);
  }

  private Quad(double[] xy, Quad projection) {
    p = xy.clone();
    this.projection = projection;
  }

  Quad projected(double[] xy) {
    if (xy == null || xy.length != 8) return this;
    boolean outside = false;
    for (int i = 0; i < 8; i++) {
      double value = xy[i];
      if (!Double.isFinite(value)
          || value < -.12
          || value > 1.12
          || Math.abs(p[i] - Math.max(0, Math.min(1, value))) > 1e-6) return this;
      outside |= value < 0 || value > 1;
    }
    Quad q = new Quad(xy);
    if (!outside || q.area() > area() * 1.18 || q.area() < area() * .97) return this;
    for (int i = 0; i < 4; i++) {
      double cross =
          (q.x(i + 1) - q.x(i)) * (q.y(i + 2) - q.y(i + 1))
              - (q.y(i + 1) - q.y(i)) * (q.x(i + 2) - q.x(i + 1));
      if (cross <= .003) return this;
    }
    return new Quad(p, q);
  }

  double x(int i) {
    return p[(i & 3) * 2];
  }

  double y(int i) {
    return p[(i & 3) * 2 + 1];
  }

  double cx() {
    return (x(0) + x(1) + x(2) + x(3)) * .25;
  }

  double cy() {
    return (y(0) + y(1) + y(2) + y(3)) * .25;
  }

  double area() {
    double a = 0;
    for (int i = 0; i < 4; i++) a += x(i) * y(i + 1) - x(i + 1) * y(i);
    return a * .5;
  }

  double length(int i, double w, double h) {
    return Math.hypot((x(i) - x(i + 1)) * w, (y(i) - y(i + 1)) * h);
  }

  // A strongly tilted tablet can have a longer projected top edge than its
  // vertical sides. Compare the lengths of the two axes after removing the
  // projective scale. Orthogonal vanishing points constrain the focal length.
  double planeAspect(double w, double h) {
    double fallback =
        Math.sqrt(length(0, w, h) * length(2, w, h) / (length(1, w, h) * length(3, w, h)));
    double dx1 = (x(1) - x(2)) * w, dx2 = (x(3) - x(2)) * w, dx3 = (x(0) - x(1) + x(2) - x(3)) * w;
    double dy1 = (y(1) - y(2)) * h, dy2 = (y(3) - y(2)) * h, dy3 = (y(0) - y(1) + y(2) - y(3)) * h;
    double det = dx1 * dy2 - dx2 * dy1;
    if (Math.abs(det) < 1e-6) return fallback;
    double g = (dx3 * dy2 - dx2 * dy3) / det, k = (dx1 * dy3 - dx3 * dy1) / det;
    double ux = ((1 + g) * (x(1) - .5) - (x(0) - .5)) * w;
    double uy = ((1 + g) * (y(1) - .5) - (y(0) - .5)) * h;
    double vx = ((1 + k) * (x(3) - .5) - (x(0) - .5)) * w;
    double vy = ((1 + k) * (y(3) - .5) - (y(0) - .5)) * h;
    double scale = Math.max(w, h);
    double f2 = -(ux * vx + uy * vy) / (g * k);
    if (Math.abs(g * k) < .006 || !(f2 > scale * scale * .25 && f2 < scale * scale * 4))
      f2 = scale * scale;
    double aspect = Math.sqrt((ux * ux + uy * uy + f2 * g * g) / (vx * vx + vy * vy + f2 * k * k));
    return Double.isFinite(aspect) && aspect > .08 && aspect < 12 ? aspect : fallback;
  }

  boolean encloses(Quad other, double tolerance) {
    for (int i = 0; i < 4; i++) {
      double dx = x(i + 1) - x(i), dy = y(i + 1) - y(i);
      double margin = tolerance * Math.hypot(dx, dy);
      for (int j = 0; j < 4; j++) {
        if (dx * (other.y(j) - y(i)) - dy * (other.x(j) - x(i)) < -margin) return false;
      }
    }
    return true;
  }

  boolean valid() {
    if (!(area() > .009)) return false;
    for (int i = 0; i < 4; i++) {
      if (x(i) < 0 || x(i) > 1 || y(i) < 0 || y(i) > 1) return false;
      double cross = (x(i + 1) - x(i)) * (y(i + 2) - y(i)) - (y(i + 1) - y(i)) * (x(i + 2) - x(i));
      if (!(cross > .003)) return false;
    }
    return true;
  }

  Quad blend(Quad other, double weight) {
    double[] a = p.clone();
    for (int i = 0; i < 8; i++) a[i] += (other.p[i] - a[i]) * weight;
    return new Quad(a);
  }

  double diff(Quad q) {
    if (q == null) return 10;
    double max = 0;
    for (int i = 0; i < 8; i++) max = Math.max(max, Math.abs(p[i] - q.p[i]));
    return max;
  }

  Point[] points(double w, double h, int rotation) {
    Point[] a = new Point[4];
    for (int i = 0; i < 4; i++) {
      double u = x(i), v = y(i);
      switch (rotation) {
        case 90:
          a[i] = new Point(v * w, (1 - u) * h);
          break;
        case 180:
          a[i] = new Point((1 - u) * w, (1 - v) * h);
          break;
        case 270:
          a[i] = new Point((1 - v) * w, u * h);
          break;
        default:
          a[i] = new Point(u * w, v * h);
      }
    }
    return a;
  }

  static Quad ordered(Point[] a, int w, int h) {
    double cx = 0, cy = 0;
    for (Point pt : a) {
      cx += pt.x * .25;
      cy += pt.y * .25;
    }
    final double xo = cx, yo = cy;
    Arrays.sort(
        a,
        (l, r) -> Double.compare(Math.atan2(l.y - yo, l.x - xo), Math.atan2(r.y - yo, r.x - xo)));
    int top = 0;
    double min = 1e8;
    for (int i = 0; i < 4; i++) {
      double v = a[i].y + a[(i + 1) % 4].y;
      if (v < min) {
        top = i;
        min = v;
      }
    }
    double[] p = new double[8];
    for (int i = 0; i < 4; i++) {
      Point t = a[(top + i) % 4];
      p[2 * i] = t.x / (w - 1);
      p[2 * i + 1] = t.y / (h - 1);
    }
    return new Quad(p);
  }

  @Override
  public String toString() {
    return Arrays.toString(p);
  }
}
