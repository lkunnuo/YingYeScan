package cn.yingye.scan;

import java.util.*;
import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;

// Compare rectified luminance, independent of preview position, exposure and display bands.
// All state belongs to the analysis thread. The previous accepted page survives a missed frame.
final class TurnGate implements AutoCloseable {
  static final int W = 84, H = 152;
  private final Mat warp = new Mat(),
      tiny = new Mat(),
      lap = new Mat(),
      soft = new Mat(),
      bg = new Mat(),
      empty = new Mat(),
      signal = new Mat();
  private final MatOfDouble mean = new MatOfDouble(), std = new MatOfDouble();
  private final Mat[] focusPatches = new Mat[6];
  private final double[] deviation = new double[1];
  private byte[] luminance;
  private final int[] borderFloor = new int[36];
  private final boolean[] bridges = new boolean[36];
  boolean checkOcclusion = true;

  static final class Sample {
    final byte[] raw = new byte[W * H], ink = new byte[W * H];
    final byte[] scene = new byte[32 * 44];

    boolean sameScene(Sample b) {
      if (b == null) return false;
      int changed = 0;
      for (int i = 0; i < scene.length; i++) {
        if (Math.abs((scene[i] & 255) - (b.scene[i] & 255)) > 20 && ++changed > 9) return false;
      }
      return true;
    }

    final double[] sharp = new double[3];
    double avg;
    int gap, missing, crossing;

    boolean dark() {
      // A video-range Y plane encodes black around 16. Ignore the narrow
      // strip where a bright case can otherwise count as screen content.
      if (avg >= 24) return false;
      int visible = 0;
      for (int y = 3; y < H - 3; y++)
        for (int x = 2; x < W - 2; x++)
          if ((raw[y * W + x] & 255) > 42 && ++visible >= 24) return false;
      return true;
    }

    Quad shape;

    double focus() {
      return Math.max(sharp[1], Math.max(sharp[0], sharp[2]));
    }

    // A low Laplacian on a margin or dark wallpaper should not provoke AF.
    // Require texture distributed through the band instead of a single edge.
    boolean hasDetail(int region) {
      int textured = 0;
      boolean vertical = region < 3;
      int start = vertical ? 10 + (region % 3) * 44 : 6 + (region % 3) * 24;
      for (int part = 0; part < 4; part++) {
        int signal = 0;
        int x0 = vertical ? 6 + part * 18 : start;
        int y0 = vertical ? start : 12 + part * 32;
        int cols = vertical ? 18 : 24, rows = vertical ? 40 : 32;
        for (int y = y0; y < y0 + rows; y++)
          for (int x = x0; x < x0 + cols; x++) signal += Math.abs(ink[y * W + x]);
        if (signal > cols * rows * 2) textured++;
      }
      return textured >= 3;
    }

    double delta(Sample b) {
      if (b == null) return 255;
      double d = 0, total = 0;
      double exposure = b.avg / Math.max(1, avg);
      // Normalize the signed detail response under automatic exposure changes.
      double gain = exposure > .58 && exposure < 1.72 ? exposure : 1;
      for (int y = 12; y < H - 10; y++)
        for (int x = 5; x < W - 5; x++) {
          int k = y * W + x;
          double a = ink[k] * gain, v = b.ink[k];
          d += Math.abs(a - v);
          total += Math.abs(a) + Math.abs(v);
        }
      return 100 * d / Math.max(total, (H - 22) * (W - 10) * 5.);
    }

    // Local cosine dissimilarity of stroke patterns. An update confined to one
    // column (e.g. a list of changing numbers) can disappear in the full-page mean.
    double localChange(Sample other) {
      return localChange(other, false);
    }

    // When most of a form stays identical, require a sustained new column
    // alongside multiple matching patches. Camera motion affects both.
    double localChange(Sample other, boolean partial) {
      if (other == null) return 1;
      double maximum = 0;
      int anchors = 0;
      for (int col = 4; col <= 72; col += 4) {
        int changedBands = 0, valid = 0;
        double score = 0;
        for (int y = 12; y < 132; y += 24) {
          int aa = 0, bb = 0, ab = 0;
          for (int j = y; j < y + 24; j++)
            for (int x = col; x < col + 8; x++) {
              int k = j * W + x;
              int a = ink[k], b = other.ink[k];
              aa += a * a;
              bb += b * b;
              ab += a * b;
            }
          if (Math.min(aa, bb) < 1800) continue;
          double shift = 1. - ab / Math.sqrt((double) aa * bb);
          if (shift > .14) changedBands++;
          valid++;
          score += shift;
        }
        if (valid >= 3 && score / valid < .05) anchors++;
        if (changedBands >= (partial ? 4 : 3)) maximum = Math.max(maximum, score / valid);
      }
      return partial && anchors < 4 ? 0 : maximum;
    }

    double offset(Sample b) {
      if (b == null) return 1;
      double changed = 0;
      for (int i = 0; i < 4; i++) {
        double a = shape.length(i, 3, 4), v = b.shape.length(i, 3, 4);
        changed = Math.max(changed, Math.abs(Math.log(a / v)));
      }
      return changed;
    }
  }

  Sample last;
  private Sample prior, stableFrame;
  private Quad prevQ, stableQ;
  private long stillSince, lastAt, swipeAt = -100000, largeDeltaAt = -100000;
  private boolean seenSwipe;
  private Sample captured;
  private int count, changed, obstructed;
  static final int MOVING = 0, WAIT = 1, BLUR = 2, SAME = 3, READY = 4, BLOCKED = 5, REALIGN = 6;

  private int pix(double x, double y, int w, int h) {
    int i = Math.max(0, Math.min(w - 1, (int) (x + .5))),
        j = Math.max(0, Math.min(h - 1, (int) (y + .5)));
    return luminance[j * w + i] & 255;
  }

  // If the crop is slightly inset, a pictured finger may appear to cross it.
  // Look just beyond the presumed gap for a continuous, dark parallel rim.
  private boolean intactOutside(
      double x,
      double y,
      double dx,
      double dy,
      double nx,
      double ny,
      int w,
      int h,
      int start,
      int end,
      int span,
      int brightness) {
    int previous = 0;
    for (int k = span + 1; k <= span * 5 / 2; k += 2) {
      int dark = 0;
      for (int j = start; j < end; j++) {
        double t = .12 + .76 * j / 35.;
        double u = x + t * dx - k * nx, v = y + t * dy - k * ny;
        if (u < 0 || u >= w || v < 0 || v >= h) continue;
        if (pix(u, v, w, h) < Math.min(65, brightness - 34)) dark++;
      }
      if (5 * dark >= 4 * (end - start)) {
        if (previous > 0) return true;
        previous = dark;
      } else previous = 0;
    }
    return false;
  }

  private void edges(Mat src, Quad q, Sample s) {
    int w = src.cols(), h = src.rows();
    if (luminance == null || luminance.length != w * h) luminance = new byte[w * h];
    src.get(0, 0, luminance);
    // Fixed sensor coordinates isolate a detector jump from an actual page turn.
    for (int j = 0; j < 44; j++)
      for (int i = 0; i < 32; i++)
        s.scene[j * 32 + i] = luminance[((2 * j + 1) * h / 88) * w + (2 * i + 1) * w / 64];
    // A finger resting across a border can be perfectly stationary. Measure a
    // contiguous loss of the screen edge, also while using a fixed crop.
    for (int i = 0; i < 4; i++) {
      double x0 = q.x(i) * (w - 1),
          y0 = q.y(i) * (h - 1),
          dx = q.x(i + 1) * (w - 1) - x0,
          dy = q.y(i + 1) * (h - 1) - y0;
      double len = Math.hypot(dx, dy), nx = -dy / len, ny = dx / len;
      int run = 0;
      int span = Math.max(7, (int) Math.round(Math.min(w, h) * .023));
      for (int j = 0; j < 36; j++) {
        double t = .12 + .76 * j / 35., x = x0 + dx * t, y = y0 + dy * t;
        int lo = 255, hi = 0;
        for (int k = -4; k <= 4; k += 2) {
          int v = pix(x + nx * k, y + ny * k, w, h);
          lo = Math.min(lo, v);
          hi = Math.max(hi, v);
        }
        // Inspect a band OUTSIDE the screen as well as its inner margin.
        // A dark patch in a photograph does not erase the physical rim.
        int floor = lo, ceiling = hi;
        for (int k = -span; k <= span; k += 2) {
          int v = pix(x + nx * k, y + ny * k, w, h);
          floor = Math.min(floor, v);
          ceiling = Math.max(ceiling, v);
        }
        borderFloor[j] = floor;
        bridges[j] = ceiling - floor < 38 && hi - lo < 24 && floor > 44;
        if (hi - lo < Math.max(14, Math.min(38, s.avg * .16))) {
          run++;
          s.gap = Math.max(s.gap, run);
          s.missing++;
        } else run = 0;
      }
      // A physical obstruction interrupts an otherwise visible bezel, with
      // the original edge still present on BOTH sides of the interruption.
      for (int a = 1; a < 35; ) {
        if (!bridges[a]) {
          a++;
          continue;
        }
        int b = a, total = 0;
        while (b < 36 && bridges[b]) total += borderFloor[b++];
        if (b - a >= 3 && b - a <= 19 && b < 36) {
          int before = 255, after = 255;
          for (int k = Math.max(0, a - 4); k < a; k++) before = Math.min(before, borderFloor[k]);
          for (int k = b; k < Math.min(36, b + 4); k++) after = Math.min(after, borderFloor[k]);
          if (total / (b - a) > Math.max(before, after) + 34
              && !intactOutside(x0, y0, dx, dy, nx, ny, w, h, a, b, span, total / (b - a)))
            s.crossing = Math.max(s.crossing, b - a);
        }
        a = b;
      }
    }
  }

  Sample read(Mat src, Quad q) {
    Sample s = new Sample();
    s.shape = q;
    Vision.warp(src, warp, q, 0, W * 2, H * 2, Imgproc.INTER_LINEAR);
    Imgproc.resize(warp, tiny, new Size(W, H), 0, 0, Imgproc.INTER_AREA);
    tiny.get(0, 0, s.raw);
    s.avg = Core.mean(tiny).val[0];
    edges(src, q, s);
    Imgproc.GaussianBlur(tiny, soft, new Size(5, 5), .84);
    Imgproc.GaussianBlur(soft, bg, new Size(11, 3), 2.8, .62);
    Core.subtract(soft, bg, signal, empty, CvType.CV_8S);
    signal.get(0, 0, s.ink);
    Imgproc.Laplacian(warp, lap, CvType.CV_16S, 1);
    for (int i = 0; i < 3; i++) s.sharp[i] = sharpness(i);
    return s;
  }

  // lap has a constant size/type. Keep six submat headers for the lifetime
  // of this analyzer instead of allocating native views on every frame.
  private double sharpness(int i) {
    if (focusPatches[i] == null) {
      int col = (i - 3) * 48;
      focusPatches[i] =
          i < 3
              ? lap.submat(24 + i * 86, 105 + i * 86, 12, W * 2 - 12)
              : lap.submat(24, H * 2 - 24, 12 + col, 60 + col);
    }
    Core.meanStdDev(focusPatches[i], mean, std);
    std.get(0, 0, deviation);
    return deviation[0];
  }

  // Called only at shutter readiness for the most recent analysis frame.
  // 0 and 2 are top and bottom, 3 and 5 are left and right.
  int softRegion(Sample s) {
    if (s.focus() < 24) return -1;
    double worst = .32;
    int region = -1;
    for (int axis = 0; axis <= 3; axis += 3) {
      double middle = axis == 0 ? s.sharp[1] : sharpness(4);
      if (middle < 24) continue;
      for (int side = axis; side <= axis + 2; side += 2) {
        double value = axis == 0 ? s.sharp[side] : sharpness(side);
        if (value < 18 && value < middle * worst && s.hasDetail(side)) {
          worst = value / middle;
          region = side;
        }
      }
    }
    return region;
  }

  int update(Sample s, Quad q, long now, boolean focusing, int delay) {
    if (captured != last) {
      captured = last;
      changed = 0;
      seenSwipe = false;
      swipeAt = largeDeltaAt = -100000;
    }
    double delta = s.delta(prior);
    // Strong transient across most of the page followed by a return to the
    // original quadrilateral is additional evidence of a page turn.
    double difference = s.delta(last);
    boolean newContent =
        difference >= 36
            || (last != null
                && difference > 6
                && delta < 15
                && q.diff(last.shape) < (difference > 15 ? .026 : .012)
                && s.localChange(last, difference <= 15) > (difference > 15 ? .27 : .22));
    changed = newContent ? Math.min(changed + 1, 3) : 0;
    if (last != null && difference > 58) largeDeltaAt = now;
    if (last != null && q.diff(last.shape) > .125) swipeAt = now;
    if (now - swipeAt < 650 && now - largeDeltaAt < 650) seenSwipe = true;
    boolean moved =
        q.diff(prevQ) > .014
            || delta > 32
            || q.diff(stableQ) > .02
            || s.delta(stableFrame) > 36
            || now - lastAt > 520;
    lastAt = now;
    prior = s;
    prevQ = q;
    if (moved || focusing) {
      stableFrame = s;
      stableQ = q;
      stillSince = now;
      obstructed = 0;
      count = 0;
      return MOVING;
    }
    count++;
    obstructed = checkOcclusion && s.crossing >= 3 ? Math.min(3, obstructed + 1) : 0;
    if (count < 3 || now - stillSince < delay) return WAIT;
    if (s.focus() < 6.) return BLUR;
    if (obstructed > 0) return obstructed >= 3 ? BLOCKED : WAIT;
    if (s.offset(last) > .12 && last != null && now - stillSince < 1650) return REALIGN;
    // A single noisy frame during exposure changes is not a turned page.
    if (last != null && changed > 0 && changed < 3 && !seenSwipe) return WAIT;
    if (!seenSwipe && s.sameScene(last)) return SAME;
    if (!newContent) {
      if (!seenSwipe || now - swipeAt > 3000 || q.diff(last.shape) > .06) return SAME;
      // Explicit page swipes can change only a number. Tiny, unaccompanied
      // changes (clock, battery, cursor) must never trigger a burst on their own.
      if (difference < 3.0) return SAME;
    }
    return READY;
  }

  // Occluded or partially swiped frames cannot be captured. Still measure
  // the transient against the last accepted area, independently of finding
  // a second, often spurious, quadrilateral in the moving content.
  void missed(Mat frame, long now) {
    if (last != null && now - swipeAt < 600 && now - largeDeltaAt > 180) {
      Sample transition = read(frame, last.shape);
      if (transition.delta(last) > 58) largeDeltaAt = now;
    }
    reset();
  }

  void reset() {
    changed = 0;
    prior = null;
    stableFrame = null;
    obstructed = 0;
    prevQ = null;
    stableQ = null;
    count = 0;
  }

  void clear() {
    reset();
    last = null;
    captured = null;
    seenSwipe = false;
  }

  public void close() {
    for (Mat patch : focusPatches) if (patch != null) patch.release();
    for (Mat m : new Mat[] {warp, tiny, lap, mean, std, soft, bg, empty, signal}) m.release();
  }
}
