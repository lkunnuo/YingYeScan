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
  private byte[] luminance;

  static final class Sample {
    final byte[] raw = new byte[W * H], ink = new byte[W * H];
    final double[] sharp = new double[3];
    double avg;
    int gap, missing;
    Quad shape;

    double focus() {
      return Math.max(sharp[1], Math.max(sharp[0], sharp[2]));
    }

    double delta(Sample b) {
      if (b == null) return 255;
      double d = 0, total = 0;
      for (int y = 12; y < H - 10; y++)
        for (int x = 5; x < W - 5; x++) {
          int k = y * W + x;
          int a = ink[k], v = b.ink[k];
          d += Math.abs(a - v);
          total += Math.abs(a) + Math.abs(v);
        }
      return 100 * d / Math.max(total, (H - 22) * (W - 10) * 5.);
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
  private int count;
  static final int MOVING = 0, WAIT = 1, BLUR = 2, SAME = 3, READY = 4, BLOCKED = 5, REALIGN = 6;

  private int pix(double x, double y, int w, int h) {
    int i = Math.max(0, Math.min(w - 1, (int) (x + .5))),
        j = Math.max(0, Math.min(h - 1, (int) (y + .5)));
    return luminance[j * w + i] & 255;
  }

  private void edges(Mat src, Quad q, Sample s) {
    int w = src.cols(), h = src.rows();
    if (luminance == null || luminance.length != w * h) luminance = new byte[w * h];
    src.get(0, 0, luminance);
    // A finger resting across a border can be perfectly stationary. Measure a
    // contiguous loss of the screen edge, also while using a fixed crop.
    for (int i = 0; i < 4; i++) {
      double x0 = q.x(i) * (w - 1),
          y0 = q.y(i) * (h - 1),
          dx = q.x(i + 1) * (w - 1) - x0,
          dy = q.y(i + 1) * (h - 1) - y0;
      double len = Math.hypot(dx, dy), nx = -dy / len, ny = dx / len;
      int run = 0;
      for (int j = 0; j < 36; j++) {
        double t = .12 + .76 * j / 35., x = x0 + dx * t, y = y0 + dy * t;
        int lo = 255, hi = 0;
        for (int k = -4; k <= 4; k += 2) {
          int v = pix(x + nx * k, y + ny * k, w, h);
          lo = Math.min(lo, v);
          hi = Math.max(hi, v);
        }
        if (hi - lo < Math.max(14, Math.min(38, s.avg * .16))) {
          run++;
          s.gap = Math.max(s.gap, run);
          s.missing++;
        } else run = 0;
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
    for (int i = 0; i < 3; i++) {
      Mat patch = lap.submat(24 + i * 86, 105 + i * 86, 12, W * 2 - 12);
      try {
        Core.meanStdDev(patch, mean, std);
        s.sharp[i] = std.toArray()[0];
      } finally {
        patch.release();
      }
    }
    return s;
  }

  int update(Sample s, Quad q, long now, boolean focusing, int delay) {
    if (captured != last) {
      captured = last;
      seenSwipe = false;
      swipeAt = largeDeltaAt = -100000;
    }
    double delta = s.delta(prior);
    // Strong transient across most of the page followed by a return to the
    // original quadrilateral is additional evidence of a page turn.
    if (last != null && s.delta(last) > 58) largeDeltaAt = now;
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
      count = 0;
      return MOVING;
    }
    count++;
    if (count < 3 || now - stillSince < delay) return WAIT;
    if (s.focus() < 6.) return BLUR;
    if (s.avg > 82 && s.gap >= 4 && s.missing <= 24) return BLOCKED;
    if (s.avg > 82 && s.gap >= 10 && s.missing > 24 && last != null && last.missing < 10)
      return BLOCKED;
    if (s.offset(last) > .12 && last != null && now - stillSince < 1650) return REALIGN;
    if (s.delta(last) < 36) {
      if (!seenSwipe || now - swipeAt > 3000 || q.diff(last.shape) > .06) return SAME;
      // Explicit page swipes can change only a number. Tiny, unaccompanied
      // changes (clock, battery, cursor) must never trigger a burst on their own.
      if (s.delta(last) < 3.0) return SAME;
    }
    return READY;
  }

  void reset() {
    prior = null;
    stableFrame = null;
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
    for (Mat m : new Mat[] {warp, tiny, lap, mean, std, soft, bg, empty, signal}) m.release();
  }
}
