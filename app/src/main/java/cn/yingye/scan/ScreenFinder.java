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
  private final int[] lowValues = new int[32];
  int blackPoint;

  // Some cameras deliver video-range luminance. Estimate the black point
  // from a sparse sample instead of assuming black is always encoded as 0.
  private int floor() {
    Arrays.fill(lowValues, 0);
    int stride = Math.max(1, gray.length / 2800);
    for (int j = 0; j < gray.length; j += stride) {
      int v = gray[j] & 255;
      if (v < lowValues.length) lowValues[v]++;
    }
    int count = 0;
    for (int i = 0; i < lowValues.length; i++) if ((count += lowValues[i]) >= 4) return i;
    return 20;
  }

  private int w, h;
  private double best;
  private Quad winner;
  private boolean phone;
  private double target;
  private Quad prior;

  private final RimFinder rim = new RimFinder();
  private int trackingFrames;
  private final double[][] glassLines = new double[4][3];
  private final double[] glassOffsets = new double[15];

  // Continuous changes in either direction count. A few isolated glyphs,
  // a bright reflection or a wallpaper dividing line cannot stand in for a side.
  double support(Quad q) {
    double sum = 0, min = 1;
    for (int i = 0; i < 4; i++) {
      double x = q.x(i) * (w - 1), y = q.y(i) * (h - 1);
      double dx = q.x(i + 1) * (w - 1) - x, dy = q.y(i + 1) * (h - 1) - y;
      double len = Math.hypot(dx, dy);
      double nx = -dy / len, ny = dx / len;
      double edge = 0;
      for (int j = 0; j < 19; j++) {
        double t = .13 + .74 * j / 18., a = x + dx * t, b = y + dy * t;
        int low = 255, high = 0;
        for (int k = -3; k <= 3; k++) {
          int lum = pix(a + k * nx, b + k * ny);
          low = Math.min(low, lum);
          high = Math.max(high, lum);
        }
        edge += clamp((high - low - 3) / 14.);
      }
      edge /= 19;
      min = Math.min(min, edge);
      sum += edge;
    }
    return .6 * sum / 4 + .4 * min;
  }

  private boolean plausible(Quad q) {
    if (q == null || !q.valid()) return false;
    if (!phone) return true;
    double shape = q.planeAspect(w, h);
    double err = Math.abs(Math.log(Math.min(shape, 1 / shape) / target));
    return err < .39;
  }

  // Straight background features can score well even on a sharply focused
  // image. Check whether a proposed side continues through either corner
  // with the same signed contrast. A real screen edge ends at the corner.
  private boolean passesCorner(Quad q, int i) {
    double x = q.x(i) * (w - 1), y = q.y(i) * (h - 1);
    double dx = q.x(i + 1) * (w - 1) - x, dy = q.y(i + 1) * (h - 1) - y;
    double len = Math.hypot(dx, dy), nx = -dy / len, ny = dx / len;
    double step = Math.max(2, Math.min(4, Math.min(w, h) * .005));
    for (int end = 0; end < 2; end++) {
      int positive = 0, negative = 0;
      for (int j = 0; j < 6; j++) {
        double offset = .045 + .022 * j;
        double t = end == 0 ? -offset : 1 + offset;
        double u = x + t * dx, v = y + t * dy;
        if (u < step || u >= w - step || v < step || v >= h - step) continue;
        int d = pix(u + step * nx, v + step * ny) - pix(u - step * nx, v - step * ny);
        if (d > 14) positive++;
        if (d < -14) negative++;
      }
      if (Math.max(positive, negative) >= 5) return true;
    }
    return false;
  }

  // Permit a modest inward correction only when this photo contradicts
  // the preview. This runs on the still image, never on a manually locked crop.
  boolean corrects(Quad hint, Quad detected) {
    if (hint == null || detected == null || !hint.valid() || !plausible(detected)) return false;
    if (!phone && Formats.infer(detected, w, h) == 0) return false;
    double scale = detected.area() / hint.area();
    if (scale < .81 || scale >= .945 || hint.diff(detected) > .12) return false;
    int matched = 0;
    for (int i = 0; i < 4; i++)
      if (Math.max(Math.abs(hint.x(i) - detected.x(i)), Math.abs(hint.y(i) - detected.y(i))) < .04)
        matched++;
    if (matched < 2) return false;
    double strength = support(detected);
    if (strength < .7 || extension(detected) > .43 || blackBand(detected) > .45) return false;
    if (strength > support(hint) + .15) return true;
    for (int i = 0; i < 4; i++) {
      double dx = hint.x(i + 1) - hint.x(i), dy = hint.y(i + 1) - hint.y(i);
      double shift =
          dx * (detected.y(i) + detected.y(i + 1) - 2 * hint.y(i))
              - dy * (detected.x(i) + detected.x(i + 1) - 2 * hint.x(i));
      if (shift > .035 * Math.hypot(dx, dy) && passesCorner(hint, i) && !passesCorner(detected, i))
        return true;
    }
    return false;
  }

  // When the sides of the phone continue past a proposed short edge,
  // that edge may be a picture or panel inside the screen. Test both
  // corners outside the candidate, skipping the bezel and rounded ends.
  double extension(Quad q) {
    double result = 0;
    for (int side = 0; side < 4; side++) {
      double across = q.length(side, w, h);
      if (across > 1.55 * q.length(side + 1, w, h)) continue;
      double depth = Math.max(10, Math.min(36, across * .115));
      double strength = 1;
      for (int corner = 0; corner < 2; corner++) {
        int i = side + corner, j = i + (corner == 0 ? -1 : 1);
        double x = q.x(i) * (w - 1), y = q.y(i) * (h - 1);
        double dx = x - q.x(j) * (w - 1), dy = y - q.y(j) * (h - 1);
        double len = Math.hypot(dx, dy);
        dx /= len;
        dy /= len;
        double run = 0;
        for (int k = 0; k < 6; k++) {
          double offset = depth * (.62 + .28 * k);
          double u = x + dx * offset, v = y + dy * offset;
          if (u < 2 || u >= w - 2 || v < 2 || v >= h - 2) continue;
          int lo = 255, hi = 0;
          for (int z = -5; z <= 5; z += 2) {
            int c = pix(u + z * dy, v - z * dx);
            lo = Math.min(lo, c);
            hi = Math.max(hi, c);
          }
          run += clamp((hi - lo - 7) / 18.);
        }
        strength = Math.min(strength, run / 6.);
        if (strength < .15) break;
      }
      result = Math.max(result, strength);
    }
    return result;
  }

  // A picture shown on a phone is often letterboxed. A uniform, dark
  // strip *beyond* a proposed edge is evidence of missing screen area.
  double blackBand(Quad q) {
    double extent = 0;
    for (int i = 0; i < 4; i++) {
      double x = q.x(i) * (w - 1), y = q.y(i) * (h - 1);
      double dx = q.x(i + 1) * (w - 1) - x, dy = q.y(i + 1) * (h - 1) - y;
      double len = Math.hypot(dx, dy);
      double span = Math.min(q.length(i + 1, w, h), len);
      double score = 0;
      for (int k = 0; k < 2; k++) {
        double dist = span * (.076 + .05 * k), total = 0;
        int lo = 255, hi = 0, dim = 0;
        for (int j = 0; j < 11; j++) {
          double t = .12 + j * .076;
          int c = pix(x + dx * t + dy * dist / len, y + dy * t - dx * dist / len);
          total += c;
          lo = Math.min(lo, c);
          hi = Math.max(hi, c);
          if (c < blackPoint + 11) dim++;
        }
        if (dim >= 10)
          score += .5 * clamp((blackPoint + 11 - total / 11) / 6.) * clamp((32 - hi + lo) / 18.);
      }
      extent = Math.max(extent, score);
    }
    return extent;
  }

  private boolean lit(Quad q) {
    int sum = 0;
    for (int j = 1; j <= 7; j++)
      for (int k = 1; k <= 5; k++) {
        double u = k / 6., v = j / 8.;
        double x = (1 - v) * (q.x(0) * (1 - u) + q.x(1) * u) + v * (q.x(3) * (1 - u) + q.x(2) * u);
        double y = (1 - v) * (q.y(0) * (1 - u) + q.y(1) * u) + v * (q.y(3) * (1 - u) + q.y(2) * u);
        sum += pix(x * (w - 1), y * (h - 1));
      }
    return sum > 35 * 128;
  }

  static double clamp(double d) {
    return Math.max(0, Math.min(1, d));
  }

  Quad find(Mat frame, boolean isPhone, Quad hint) {
    return find(frame, isPhone, hint, Quad.PHONE);
  }

  Quad find(Mat frame, boolean isPhone, Quad hint, double ratio) {
    return identify(frame, isPhone, hint, ratio, false);
  }

  private final ScreenSurface surface = new ScreenSurface();
  private ScreenSurface.Match liveSurface;

  ScreenSurface.Match surface(Mat frame, boolean isPhone, Quad hint, double ratio) {
    if ((!isPhone && ratio != Formats.SMART) || ratio > .59) return null;
    int size = frame.cols() * frame.rows();
    if (gray == null || gray.length != size) gray = new byte[size];
    frame.get(0, 0, gray);
    ScreenSurface.Match m = surface.find(gray, frame.cols(), frame.rows(), ratio);
    if (m == null) return null;
    // A bright sub-panel inside a recent complete display is not a replacement.
    if (hint != null
        && hint.area() < .96
        && hint.area() > m.q.area() * 1.22
        && hint.encloses(m.q, .018)) return null;
    return m;
  }

  boolean visibleOnly() {
    return liveSurface != null && liveSurface.partial;
  }

  boolean closeUp() {
    return liveSurface != null && liveSurface.near;
  }

  Quad track(Mat frame, boolean isPhone, Quad hint, double ratio) {
    liveSurface = surface(frame, isPhone, hint, ratio);
    if (liveSurface != null) {
      trackingFrames = 0;
      supportedHint = null;
      nestedScreen = false;
      return liveSurface.q;
    }
    return identify(frame, isPhone, hint, ratio, true);
  }

  private boolean nestedScreen;

  boolean foundNestedScreen() {
    return nestedScreen;
  }

  private Quad identify(Mat frame, boolean isPhone, Quad hint, double ratio, boolean live) {
    liveSurface = null;
    nestedScreen = false;
    Quad primary = displayEdge(locate(frame, isPhone, hint, ratio, live));
    // A bright desk mat can form a convincing page around a smaller phone.
    // Only reconsider this on a full search in automatic object mode.
    if (isPhone
        || ratio != Formats.SMART
        || primary == null
        || trackingFrames != 0
        || primary == supportedHint
        || primary.area() < .42
        || Formats.infer(primary, w, h) > 0) return primary;
    Quad inner = displayEdge(locate(frame, true, null, Quad.PHONE, false));
    phone = false;
    target = .707;
    if (inner == null
        || inner.area() < .14
        || inner.area() > .84 * primary.area()
        || Formats.infer(inner, w, h) == 0
        || !primary.encloses(inner, .015)
        || support(inner) < .68
        || !bezel(inner, true)) return primary;
    nestedScreen = true;
    return inner;
  }

  // A bright case and a dark desk can make the outside of the case win.
  // Only move an edge inward across a narrow dark strip when the rise into
  // the display is continuous. A black page with no visible inner edge keeps
  // its original outline. Steady tracking never pays for this refinement.
  private Quad displayEdge(Quad q) {
    if (q == null
        || trackingFrames > 0
        || q == supportedHint
        || (!phone && Formats.infer(q, w, h) == 0)) return q;
    int dark = Math.min(32, blackPoint + 11);
    // Bound each inward move by the size of the object, not the viewfinder.
    // A small phone can have a full column of text inside a camera-sized band.
    double shortSide = Math.min(w, h);
    for (int i = 0; i < 4; i++) shortSide = Math.min(shortSide, q.length(i, w, h));
    int limit = (int) Math.max(8, Math.min(42, shortSide * .062));
    boolean changed = false;
    for (int side = 0; side < 4; side++) {
      double x = q.x(side) * (w - 1), y = q.y(side) * (h - 1);
      double dx = q.x(side + 1) * (w - 1) - x, dy = q.y(side + 1) * (h - 1) - y;
      double len = Math.hypot(dx, dy), nx = -dy / len, ny = dx / len;
      int count = 0;
      double sum = 0, s = 0, ss = 0, st = 0;
      for (int j = 0; j < glassOffsets.length; j++) {
        double t = .15 + .05 * j, u = x + dx * t, v = y + dy * t;
        int run = 0, low = 255;
        glassOffsets[j] = 0;
        for (int k = 0; k <= limit; k++) {
          int a = pix(u + k * nx, v + k * ny);
          if (a <= dark) {
            run++;
            low = Math.min(low, a);
            continue;
          }
          if (run >= 3
              && k >= 4
              && pix(u + (k + 2) * nx, v + (k + 2) * ny) > low + 17
              && pix(u + (k + 5) * nx, v + (k + 5) * ny) > low + 15
              && pix(u + (k + 9) * nx, v + (k + 9) * ny) > low + 12) {
            glassOffsets[j] = k - 1;
            count++;
            sum += k - 1;
            s += t;
            ss += t * t;
            st += t * (k - 1);
            break;
          }
          if (k >= Math.max(5, limit / 3) || run > 0) break;
        }
        if (count + glassOffsets.length - j - 1 < 12) break;
      }
      double a = 0, b = 0;
      if (count >= 12) {
        double slope = (count * st - s * sum) / (count * ss - s * s),
            offset = (sum - s * slope) / count;
        int agree = 0;
        for (int j = 0; j < glassOffsets.length; j++)
          if (glassOffsets[j] > 0
              && Math.abs(glassOffsets[j] - offset - slope * (.15 + .05 * j)) < 2) agree++;
        if (agree >= 12
            && offset >= 1
            && offset + slope >= 1
            && Math.max(offset, offset + slope) < limit
            && Math.abs(slope) < .045 * len) {
          a = offset;
          b = slope;
          changed = true;
        }
      }
      double A = -(dy + b * ny), B = dx + b * nx;
      glassLines[side][0] = A;
      glassLines[side][1] = B;
      glassLines[side][2] = A * (x + a * nx) + B * (y + a * ny);
    }
    if (!changed) return q;
    Quad adjusted = intersections(q, glassLines);
    return plausible(adjusted)
            && adjusted.area() > .8 * q.area()
            // A row of equally spaced characters can pass the sparse line fit.
            // Recheck using a different sampling interval before moving inward.
            && support(adjusted) >= Math.max(.68, support(q) - .08)
            && blackBand(adjusted) < .45
        ? adjusted
        : q;
  }

  // Fast path for a steady rig. All four old lines must still be supported
  // by a coherent, narrow transition. Periodic full searches bound drift.
  // Search the outside band of a previously lit screen. A black OLED page
  // can merge with its bezel while the outer case stays in exactly the same place.
  private boolean bezel(Quad q) {
    return bezel(q, false);
  }

  private boolean bezel(Quad q, boolean nested) {
    double shortEdge = Double.MAX_VALUE;
    for (int i = 0; i < 4; i++) shortEdge = Math.min(shortEdge, q.length(i, w, h));
    int depth = Math.max(4, Math.min(22, (int) Math.round(shortEdge * .056)));
    for (int i = 0; i < 4; i++) {
      double x = q.x(i) * (w - 1), y = q.y(i) * (h - 1);
      double dx = q.x(i + 1) * (w - 1) - x, dy = q.y(i + 1) * (h - 1) - y;
      double len = Math.hypot(dx, dy), nx = -dy / len, ny = dx / len;
      int count = 0;
      for (int j = 0; j < 13; j++) {
        double t = .14 + .72 * j / 12., u = x + dx * t, v = y + dy * t;
        int low = 255, high = 0, dark = 0;
        for (int k = -depth; k <= (nested ? depth : 1); k++) {
          int c = pix(u + nx * k, v + ny * k);
          if (c < 53) dark++;
          low = Math.min(low, c);
          high = Math.max(high, c);
        }
        if (low < 53 && high - low > 12 && (!nested || dark >= 3)) count++;
      }
      if (count < 9) return false;
    }
    return true;
  }

  // A three-sided bezel completed by an unrelated bright line is less
  // credible than another candidate with consistent rim evidence. This is
  // only a tie breaker; white cases and reflections can lack a dark side.
  double rimMismatch(Quad q) {
    int first = 11, second = 11;
    int span = Math.max(4, Math.min(10, Math.min(w, h) / 72));
    int limit = blackPoint + 38;
    for (int i = 0; i < 4; i++) {
      double x = q.x(i) * (w - 1), y = q.y(i) * (h - 1);
      double dx = q.x(i + 1) * (w - 1) - x, dy = q.y(i + 1) * (h - 1) - y;
      double len = Math.hypot(dx, dy), nx = -dy / len, ny = dx / len;
      int present = 0;
      for (int j = 0; j < 11; j++) {
        double t = .15 + j * .07, u = x + t * dx, v = y + t * dy;
        for (int k = -span; k <= span; k += 2)
          if (pix(u + k * nx, v + k * ny) < limit) {
            present++;
            break;
          }
      }
      if (present < first) {
        second = first;
        first = present;
      } else second = Math.min(second, present);
      if (second <= 6) return 0;
    }
    return clamp((second - 6) / 4.) * clamp((5 - first) / 4.);
  }

  private Quad supportedHint;

  private boolean stationary(Quad q) {
    for (int i = 0; i < 4; i++) {
      double x = q.x(i) * (w - 1), y = q.y(i) * (h - 1);
      double dx = q.x(i + 1) * (w - 1) - x, dy = q.y(i + 1) * (h - 1) - y;
      double len = Math.hypot(dx, dy), nx = -dy / len, ny = dx / len;
      int count = 0;
      for (int j = 0; j < 16; j++) {
        double t = .14 + .72 * j / 15., u = x + dx * t, v = y + dy * t;
        int c = pix(u + 2 * nx, v + 2 * ny) - pix(u - 2 * nx, v - 2 * ny);
        if (Math.abs(c) < 9) continue;
        int a = pix(u + 4 * nx, v + 4 * ny) - pix(u, v);
        int b = pix(u, v) - pix(u - 4 * nx, v - 4 * ny);
        if (Math.abs(c) >= .8 * Math.max(Math.abs(a), Math.abs(b))) count++;
      }
      if (count < 11) return false;
    }
    return true;
  }

  boolean complete(Quad q) {
    if (liveSurface != null && liveSurface.q == q) return !liveSurface.partial;
    return plausible(q) && (q == supportedHint || support(q) >= .52);
  }

  boolean stillVisible(Quad q) {
    if (!plausible(q)) return false;
    return support(q) >= .52 || ((phone || Formats.infer(q, w, h) > 0) && bezel(q));
  }

  private Quad locate(Mat frame, boolean isPhone, Quad hint, double ratio, boolean live) {
    Quad recent = supportedHint;
    supportedHint = null;
    phone = isPhone;
    target = phone ? Formats.validate(ratio) : .707;
    prior = hint;
    w = frame.cols();
    h = frame.rows();
    if (gray == null || gray.length != w * h) gray = new byte[w * h];
    if (live && plausible(hint) && trackingFrames < 6) {
      frame.get(0, 0, gray);
      if (stationary(hint)) {
        trackingFrames++;
        return hint;
      }
      if (recent != null && recent.diff(hint) < .002 && bezel(hint) && !lit(hint)) {
        trackingFrames++;
        return supportedHint = hint;
      }
    }
    trackingFrames = 0;
    Imgproc.GaussianBlur(frame, blur, new Size(5, 5), 1.15);
    blur.get(0, 0, gray);
    blackPoint = floor();
    best = 0;
    winner = null;
    double otsu =
        Imgproc.threshold(blur, mask, 0, 255, Imgproc.THRESH_BINARY | Imgproc.THRESH_OTSU);

    scan();
    if (best < .82) {

      Imgproc.Canny(blur, mask, 26, 79);
      Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel);
      scan();
    }
    if (best < .67 && otsu > 90) {

      Imgproc.threshold(
          blur, mask, Math.min(225, Math.max(otsu + 24, 154)), 255, Imgproc.THRESH_BINARY);
      scan();
    }
    Quad contour = winner == null || best < .445 ? null : refine(winner);
    boolean sound = plausible(contour);
    double evidence = sound ? support(contour) : 0;
    if (sound && contour.area() > .105 && extension(contour) < .39) {
      if (evidence > .74 && lit(contour)) {
        double aspect = contour.planeAspect(w, h);
        double proportion = Math.min(aspect, 1 / aspect);
        if ((phone || (proportion > .35 && proportion < .61) || contour.area() > .52)
            && blackBand(contour) < .46) return contour;
      }
      if (evidence > .93 && blackBand(contour) < .46) {
        double a = contour.planeAspect(w, h), shape = Math.min(a, 1 / a);
        if (Math.abs(shape - (phone ? target : Quad.PHONE)) < .065) return contour;
      }
    }
    Quad outline = rim.locate(frame, this, target, phone, prior);
    if (outline != null
        && plausible(hint)
        && outline.diff(hint) < .046
        && !lit(hint)
        && bezel(hint)) return supportedHint = hint;
    if (outline != null
        && (!sound
            || evidence < .62
            // Aligned row numbers can pull just one side of a dark page inward.
            // A nearby rim with continuous support on all sides can recover
            // those characters even when both candidates have similar areas.
            || (rim.score > .76
                && outline.diff(contour) <= .062
                && outline.area() >= .91 * contour.area()
                && !lit(contour)
                && support(outline) > Math.max(.80, evidence + .06))
            || (outline.area() > contour.area() * 1.14 && rim.score > .69)
            || (rim.score > .76
                && outline.diff(contour) > .062
                && outline.area() > .86 * contour.area())
            || (outline.encloses(contour, .033) && outline.area() > contour.area() * 1.12)))
      return outline;
    if (sound && evidence > .49) return contour;
    return outline;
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
    boolean display = phone || Formats.infer(q, w, h) > 0;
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
          if (g < 0 && display) val *= .42;
          if (g > 0 && samples[k] < 50 && display) val *= 1.32;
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
    return intersections(q, lines);
  }

  private Quad intersections(Quad q, double[][] lines) {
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
    rim.close();
    for (Mat m : new Mat[] {blur, mask, hierarchy, kernel, poly, approx, hull}) m.release();
  }
}
