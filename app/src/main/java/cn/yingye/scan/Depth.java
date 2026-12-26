package cn.yingye.scan;

import android.util.Log;
import java.io.*;
import java.util.*;
import org.opencv.calib3d.Calib3d;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;
import org.opencv.video.Video;

// All alignment is measured on rectified downscaled images. Apply the composed
// transform directly to each original, then reject mismatches before blending.
final class Depth {
  private static final String TAG = "YingYe";

  static File extra(File main, int index) {
    return new File(main.getParentFile(), "focus" + index + ".jpg");
  }

  static int combine(Mat base, File raw, Quad q, int rot, boolean phone, double ratio) {
    int used = 0;
    if (q.area() > .985) return 0;
    for (int i = 0; i < 2; i++) {
      File file = extra(raw, i);
      if (!file.isFile()) continue;
      Mat src =
          Imgcodecs.imread(
              file.getPath(), Imgcodecs.IMREAD_COLOR | Imgcodecs.IMREAD_IGNORE_ORIENTATION);
      Mat g1 = new Mat(), g2 = new Mat(), small = new Mat(), other = new Mat(), hom = null;
      try {
        if (src.empty()) continue;
        Quad candidate = Vision.detect(src, rot, phone, q, ratio);
        if (candidate == null) candidate = q;
        if (candidate.diff(q) > .10) continue;
        double factor = Math.min(1, 1280.0 / Math.max(base.rows(), base.cols()));
        int w = (int) Math.round(factor * base.cols()), h = (int) Math.round(factor * base.rows());
        Imgproc.resize(base, small, new Size(w, h), 0, 0, Imgproc.INTER_AREA);
        Imgproc.cvtColor(small, g1, Imgproc.COLOR_BGR2GRAY);
        Vision.warp(src, small, candidate, rot, w, h, Imgproc.INTER_LINEAR);
        Imgproc.cvtColor(small, g2, Imgproc.COLOR_BGR2GRAY);
        hom = registration(g1, g2);
        if (hom == null) continue;
        Quad aligned = adjust(candidate, hom, src, rot, w, h);
        if (aligned == null) continue;
        Vision.warp(src, other, aligned, rot, base.cols(), base.rows(), Imgproc.INTER_CUBIC);
        src.release();
        int percent = blend(base, other);
        if (percent > 0) used++;
        Log.i(TAG, "depth layer=" + i + " accepted=" + percent + "%");
      } catch (Exception ex) {
        Log.w(TAG, "depth fallback", ex);
      } finally {
        if (hom != null) hom.release();
        src.release();
        g1.release();
        g2.release();
        small.release();
        other.release();
      }
    }
    return used;
  }

  // Downscale explicitly for predictable sampling on devices with vectorized pyrDown kernels.
  // Keep subpixel motion from large to small scales, evaluated at native resolution last.
  private static void track(
      Mat a, Mat b, MatOfPoint2f p, MatOfPoint2f t, MatOfByte stat, MatOfFloat errors) {
    Mat x = new Mat(), y = new Mat();
    MatOfPoint2f from = new MatOfPoint2f();
    try {
      Point[] pts = p.toArray(), estimated = null;
      int levels = Math.min(a.cols(), a.rows()) < 300 ? 2 : 3;
      double previousX = 1, previousY = 1;
      for (int level = levels; level >= 0; level--) {
        int w = a.cols() >> level, h = a.rows() >> level;
        double sx = w / (double) a.cols(), sy = h / (double) a.rows();
        Point[] here = new Point[pts.length];
        for (int k = 0; k < pts.length; k++) {
          here[k] = new Point((pts[k].x + .5) * sx - .5, (pts[k].y + .5) * sy - .5);
          if (estimated != null) {
            estimated[k].x = (estimated[k].x + .5) * sx / previousX - .5;
            estimated[k].y = (estimated[k].y + .5) * sy / previousY - .5;
          }
        }
        from.fromArray(here);
        if (estimated != null) t.fromArray(estimated);
        if (level > 0) {
          Imgproc.resize(a, x, new Size(w, h), 0, 0, Imgproc.INTER_AREA);
          Imgproc.resize(b, y, new Size(w, h), 0, 0, Imgproc.INTER_AREA);
        }
        Video.calcOpticalFlowPyrLK(
            level == 0 ? a : x,
            level == 0 ? b : y,
            from,
            t,
            stat,
            errors,
            new Size(19, 19),
            0,
            new TermCriteria(TermCriteria.COUNT | TermCriteria.EPS, 30, .01),
            estimated == null ? 0 : Video.OPTFLOW_USE_INITIAL_FLOW);
        estimated = t.toArray();
        previousX = sx;
        previousY = sy;
      }
    } finally {
      x.release();
      y.release();
      from.release();
    }
  }

  static Mat registration(Mat a, Mat b) {
    MatOfPoint pts = new MatOfPoint();
    MatOfPoint2f p = new MatOfPoint2f(), t = new MatOfPoint2f();
    MatOfByte stat = new MatOfByte();
    MatOfFloat errors = new MatOfFloat();
    Mat mask = new Mat(), check = new Mat(), diff = new Mat(), soft = new Mat();
    Mat h = null;
    try {
      Imgproc.goodFeaturesToTrack(a, pts, 450, .012, Math.max(7, a.cols() / 65));
      if (pts.rows() < 20) return null;
      p.fromArray(pts.toArray());
      track(a, b, p, t, stat, errors);
      byte[] ok = stat.toArray();
      float[] err = errors.toArray();
      Point[] x = p.toArray(), y = t.toArray();
      List<Point> from = new ArrayList<>(), to = new ArrayList<>();
      for (int i = 0; i < ok.length; i++) {
        if (ok[i] == 0
            || err[i] > 29
            || Math.hypot(x[i].x - y[i].x, x[i].y - y[i].y)
                > .075 * Math.max(a.width(), a.height())) continue;
        from.add(x[i]);
        to.add(y[i]);
      }
      if (from.size() < 20 || from.size() < .44 * ok.length) return null;
      p.fromList(from);
      t.fromList(to);
      h = Calib3d.findHomography(p, t, Calib3d.RANSAC, 1.75, mask);
      if (h.empty() || Core.countNonZero(mask) < Math.max(18, .70 * from.size())) return null;
      int tiles = 0;
      byte[] inliers = new byte[(int) mask.total()];
      mask.get(0, 0, inliers);
      for (int i = 0; i < inliers.length; i++)
        if (inliers[i] != 0) {
          Point pt = from.get(i);
          tiles |= 1 << ((int) (3 * pt.y / a.rows()) * 3 + (int) (3 * pt.x / a.cols()));
        }
      if (Integer.bitCount(tiles) < 5) return null;
      Imgproc.warpPerspective(
          b,
          check,
          h,
          a.size(),
          Imgproc.WARP_INVERSE_MAP | Imgproc.INTER_LINEAR,
          Core.BORDER_REFLECT_101,
          Scalar.all(0));
      Imgproc.GaussianBlur(a, soft, new Size(5, 5), 1.15);
      Imgproc.GaussianBlur(check, check, new Size(5, 5), 1.15);
      Core.absdiff(soft, check, diff);
      if (Core.mean(diff).val[0] > 12) return null;
      Imgproc.threshold(diff, diff, 43, 255, Imgproc.THRESH_BINARY);
      if (Core.countNonZero(diff) > .032 * diff.total()) return null;
      Mat r = h;
      h = null;
      return r;
    } finally {
      if (h != null) h.release();
      for (Mat m : new Mat[] {pts, p, t, stat, errors, mask, check, diff, soft}) m.release();
    }
  }

  private static Quad adjust(Quad q, Mat h, Mat src, int rot, int w, int height) {
    MatOfPoint2f rect = new MatOfPoint2f(Quad.FULL.points(w - 1, height - 1, 0));
    MatOfPoint2f original = new MatOfPoint2f(q.points(1, 1, 0)), points = new MatOfPoint2f();
    Mat project = Imgproc.getPerspectiveTransform(rect, original);
    try {
      Core.perspectiveTransform(rect, points, h);
      Core.perspectiveTransform(points, points, project);
      double[] coords = new double[8];
      int j = 0;
      for (Point v : points.toArray()) {
        coords[j++] = v.x;
        coords[j++] = v.y;
      }
      Quad next = new Quad(coords);
      return next.valid() && q.diff(next) < .06 ? next : null;
    } finally {
      rect.release();
      original.release();
      points.release();
      project.release();
    }
  }

  // A confidence grid avoids 3 full-size floating point weight images. Compare
  // high-frequency energy and low-frequency correspondence separately.
  private static Mat detail(Mat rgb, Size grid, Mat low) {
    Mat g = new Mat(), detail = new Mat();
    try {
      Imgproc.cvtColor(rgb, g, Imgproc.COLOR_BGR2GRAY);
      Imgproc.GaussianBlur(g, g, new Size(3, 3), .72);
      Imgproc.GaussianBlur(g, low, new Size(9, 9), 2.1);
      Core.absdiff(g, low, g);
      Imgproc.resize(g, detail, grid, 0, 0, Imgproc.INTER_AREA);
      return detail;
    } finally {
      g.release();
    }
  }

  static int blend(Mat a, Mat b) {
    int w = a.cols(), h = a.rows(), gw = Math.max(3, w / 50), gh = Math.max(3, h / 50);
    Size size = new Size(gw, gh);
    Mat low1 = new Mat(),
        low2 = new Mat(),
        err = new Mat(),
        score = new Mat(gh, gw, CvType.CV_8U),
        weights = new Mat(),
        opacity = new Mat(),
        block = new Mat();
    Mat d1 = null, d2 = null;
    try {
      d1 = detail(a, size, low1);
      d2 = detail(b, size, low2);
      Core.absdiff(low1, low2, low1);
      low2.release();
      Imgproc.resize(low1, err, size, 0, 0, Imgproc.INTER_AREA);
      low1.release();
      byte[] x = new byte[gw * gh], y = x.clone(), e = x.clone(), scores = x.clone();
      d1.get(0, 0, x);
      d2.get(0, 0, y);
      err.get(0, 0, e);
      double total = 0;
      for (int i = 0; i < x.length; i++) {
        double l = x[i] & 255, r = y[i] & 255, v = e[i] & 255;
        double conf = ScreenFinder.clamp((r - l - .16 * l - .6) / Math.max(1., .24 * l));
        if (v > Math.min(15, 6 + r * .7) || r < 3) conf = 0;
        scores[i] = (byte) Math.round(255 * conf);
        total += conf;
      }
      int pct = (int) Math.round(100 * total / x.length);
      if (pct < 1) return 0;
      score.put(0, 0, scores);
      Imgproc.GaussianBlur(score, score, new Size(3, 3), .67);
      Imgproc.resize(score, weights, new Size(w, h), 0, 0, Imgproc.INTER_LINEAR);
      for (int top = 0; top < h; top += 144) {
        int bottom = Math.min(h, top + 144);
        Mat wr = weights.rowRange(top, bottom),
            aa = a.rowRange(top, bottom),
            bb = b.rowRange(top, bottom),
            inv = new Mat();
        try {
          wr.convertTo(opacity, CvType.CV_32F, 1. / 255.);
          opacity.convertTo(inv, CvType.CV_32F, -1, 1);
          Imgproc.blendLinear(aa, bb, inv, opacity, block);
          block.copyTo(aa);
        } finally {
          wr.release();
          aa.release();
          bb.release();
          inv.release();
        }
      }
      return pct;
    } finally {
      if (d1 != null) d1.release();
      if (d2 != null) d2.release();
      for (Mat m : new Mat[] {low1, low2, err, score, weights, opacity, block}) m.release();
    }
  }
}
