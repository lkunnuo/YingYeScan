package cn.yingye.scan;

import java.io.*;
import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

final class Vision {
  static final int FAST = 0, HD = 1, TEXT = 2, ORIGINAL = 3, DEPTH = 4;
  static final String[] MODES = {"极速", "高清", "净白", "原色", "斜拍景深"};
  static final String[] EXPLAIN = {
    "缩短处理时间，适合大量连拍", "保留彩色，减弱彩纹并增强细字", "压低底灰，输出黑白文字", "保留颜色，仅进行几何校正", "测试功能 · 稳定机位分焦拍摄，拍完再翻页"
  };
  static volatile boolean loaded;

  static synchronized void load() {
    if (loaded) return;
    System.loadLibrary("opencv_java4");
    Core.setNumThreads(2);
    loaded = true;
  }

  static void upright(Mat src, Mat dst, int rotation) {
    if (rotation == 90) Core.rotate(src, dst, Core.ROTATE_90_CLOCKWISE);
    else if (rotation == 270) Core.rotate(src, dst, Core.ROTATE_90_COUNTERCLOCKWISE);
    else if (rotation == 180) Core.rotate(src, dst, Core.ROTATE_180);
    else src.copyTo(dst);
  }

  static void warp(Mat src, Mat dst, Quad q, int rotation, int ww, int hh, int interpolation) {
    boolean clipped = q.projection != null;
    MatOfPoint2f from =
        new MatOfPoint2f(
            (clipped ? q.projection : q).points(src.cols() - 1, src.rows() - 1, rotation));
    MatOfPoint2f to = new MatOfPoint2f(Quad.FULL.points(ww - 1, hh - 1, 0));
    Mat trans = Imgproc.getPerspectiveTransform(from, to);
    try {
      // Never mirror a glyph into a region the sensor did not capture.
      Imgproc.warpPerspective(
          src,
          dst,
          trans,
          new Size(ww, hh),
          interpolation,
          clipped ? Core.BORDER_CONSTANT : Core.BORDER_REFLECT_101,
          Scalar.all(0));
    } finally {
      from.release();
      to.release();
      trans.release();
    }
  }

  static Quad detect(Mat src, int rotation, boolean screen, Quad hint) {
    return detect(src, rotation, screen, hint, Quad.PHONE);
  }

  static Quad detect(Mat src, int rotation, boolean screen, Quad hint, double ratio) {
    return detect(src, rotation, screen, hint, ratio, null, false);
  }

  private static Quad detect(
      Mat src, int rotation, boolean screen, Quad hint, double ratio, Render still, boolean fast) {
    boolean reconcile = still != null;
    Mat small = new Mat(), gray = new Mat(), upright = new Mat();
    try (ScreenFinder f = new ScreenFinder()) {
      double scale = Math.min(1, 920. / Math.max(src.cols(), src.rows()));
      Imgproc.resize(src, small, new Size(), scale, scale, Imgproc.INTER_LINEAR);
      Imgproc.cvtColor(small, gray, Imgproc.COLOR_BGR2GRAY);
      upright(gray, upright, rotation);
      if (reconcile) {
        ScreenSurface.Match m = f.surface(upright, screen, hint, ratio);
        if (m != null) {
          still.partial = m.partial;
          still.near = m.near;
          still.lightScreen = true;
          return m.q;
        }
        if (fast && hint != null && hint.valid()) return hint;
      }
      // A saved photograph provides an independent look at a moving scene.
      // Don't give a stale preview a second vote during final localization.
      Quad q = f.find(upright, screen, reconcile ? null : hint, ratio);
      if (!f.complete(q)) q = null;
      if (!reconcile || (q != null && f.foundNestedScreen())) return q;
      if (f.corrects(hint, q)) return q;
      Quad chosen = select(hint, q);
      // A phone may have moved between preview and exposure. Preserve the
      // uncropped photo for review if the old edges have disappeared.
      if (chosen != null && chosen == hint && chosen.diff(q) >= .085 && !f.stillVisible(hint))
        return null;
      return chosen;
    } finally {
      small.release();
      gray.release();
      upright.release();
    }
  }

  static Quad select(Quad hint, Quad detected) {
    if (hint == null || !hint.valid()) return detected;
    if (detected == null) return hint;
    // Avoid replacing a complete live frame with a wallpaper card. If live
    // tracking found a smaller region, accept a verified enclosing screen.
    if (detected.area() < hint.area() * .81) return hint;
    if (hint.diff(detected) < .085) {
      if (detected.area() < hint.area() * .945 && !detected.encloses(hint, .012)) return hint;
      return detected;
    }
    if (detected.area() > 1.13 * hint.area() && detected.encloses(hint, .04)) return detected;
    return hint;
  }

  static final class Render {
    Quad corners;
    boolean screen, partial, near, lightScreen;
    double ratio;
    int w, h, layers;
    long processingMs;
  }

  static void save(Mat image, File out, int quality) throws IOException {
    MatOfInt options = new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, quality);
    try {
      if (!Imgcodecs.imwrite(out.getAbsolutePath(), image, options) || out.length() < 20)
        throw new IOException("照片写入失败，请检查存储空间");
    } finally {
      options.release();
    }
  }

  static Render render(
      File srcFile,
      File out,
      File thumb,
      Quad hint,
      int rotation,
      boolean screen,
      int mode,
      boolean auto,
      int turns)
      throws IOException {
    return render(srcFile, out, thumb, hint, rotation, screen, mode, auto, turns, Quad.PHONE);
  }

  static Render render(
      File srcFile,
      File out,
      File thumb,
      Quad hint,
      int rotation,
      boolean screen,
      int mode,
      boolean auto,
      int turns,
      double ratio)
      throws IOException {
    long ts = System.nanoTime();
    Mat src =
        Imgcodecs.imread(
            srcFile.getPath(), Imgcodecs.IMREAD_COLOR | Imgcodecs.IMREAD_IGNORE_ORIENTATION);
    Mat result = new Mat(), small = new Mat();
    try {
      if (src.empty()) throw new IOException("无法读取原照片");
      boolean swap = rotation % 180 != 0;
      int width = swap ? src.rows() : src.cols(), height = swap ? src.cols() : src.rows();
      Render r = new Render();
      Quad q = hint;
      // Even a fast shutter can follow a stale preview. Recheck the small
      // luminance plane, leaving a user lock or a manual edit untouched.
      if (auto && (mode != FAST || q == null || screen || ratio == Formats.SMART)) {
        q = detect(src, rotation, screen, hint, ratio, r, mode == FAST);
      }
      if (q == null || !q.valid()) q = Quad.FULL;
      if (ratio == Formats.SMART) {
        double inferred = q.area() < .992 ? Formats.infer(q, width, height) : 0;
        screen = inferred > 0;
        ratio = screen ? inferred : Quad.PHONE;
      }
      if (r.near) screen = false;
      double w = Math.max(q.length(0, width, height), q.length(2, width, height));
      double h = Math.max(q.length(1, width, height), q.length(3, width, height));
      if (screen && q.area() < .992) {
        boolean portrait = q.planeAspect(width, height) <= 1;
        double target = portrait ? ratio : 1 / ratio;
        // Preserve detail from the most resolved edge while limiting enlargement.
        double a = Math.min(Math.max(w, h * target), Math.min(w, h * target) * 1.38);
        w = a;
        h = w / target;
      }
      double scale = Math.min(1, (mode == FAST ? 2150. : 4000.) / Math.max(w, h));
      scale = Math.min(scale, Math.sqrt(12_000_000.0 / (w * h)));
      int ww = Math.max(16, (int) Math.round(w * scale)),
          hh = Math.max(16, (int) Math.round(h * scale));
      if (rotation == 0 && q.area() > .999999 && ww == src.cols() && hh == src.rows()) {
        result.release();
        result = src;
        src = new Mat();
      } else if (rotation == 0
          && !screen
          && mode >= ScanCopy.COLOR
          && q.x(0) == q.x(3)
          && q.x(1) == q.x(2)
          && q.y(0) == q.y(1)
          && q.y(2) == q.y(3)
          && scale >= .999999) {
        result.release();
        result = ScanCopy.region(src, q);
      } else {
        warp(
            src,
            result,
            q,
            rotation,
            ww,
            hh,
            mode == FAST ? Imgproc.INTER_LINEAR : Imgproc.INTER_CUBIC);
      }
      src.release();
      int used =
          mode == DEPTH && q.projection == null
              ? Depth.combine(result, srcFile, q, rotation, screen, ratio)
              : 0;
      byte[] tone = r.lightScreen && (mode == FAST || mode == HD) ? ScreenTone.table(result) : null;
      if (mode == TEXT || mode == HD || mode == DEPTH || tone != null) enhance(result, mode, tone);
      if (mode >= ScanCopy.COLOR) ScanCopy.filter(result, mode);
      if (turns % 4 != 0) upright(result, result, (turns % 4) * 90);
      save(result, out, mode == FAST ? 89 : 95);
      double factor = Math.min(1, 360. / Math.max(result.rows(), result.cols()));
      Imgproc.resize(result, small, new Size(), factor, factor, Imgproc.INTER_AREA);
      save(small, thumb, 85);
      r.w = result.cols();
      r.h = result.rows();
      r.corners = q;
      r.screen = screen;
      r.ratio = ratio;
      r.layers = used;
      r.processingMs = (System.nanoTime() - ts) / 1_000_000L;
      return r;
    } finally {
      src.release();
      result.release();
      small.release();
    }
  }

  static void enhance(Mat image, int mode) {
    enhance(image, mode, null);
  }

  private static void enhance(Mat image, int mode, byte[] tone) {
    Mat lum = new Mat(), temp = new Mat(), channel = new Mat();
    try {
      if (mode == TEXT) Imgproc.cvtColor(image, lum, Imgproc.COLOR_BGR2GRAY);
      else {
        Imgproc.cvtColor(image, image, Imgproc.COLOR_BGR2YCrCb);
        Core.extractChannel(image, lum, 0);
        // Keep the luma strokes intact. Suppress high-frequency colour beating.
        for (int i = 1; mode != FAST && i < 3; i++) {
          Core.extractChannel(image, channel, i);
          Imgproc.resize(channel, temp, new Size(), .5, .5, Imgproc.INTER_AREA);
          Imgproc.GaussianBlur(temp, temp, new Size(3, 3), .75);
          Imgproc.resize(temp, channel, image.size(), 0, 0, Imgproc.INTER_LINEAR);
          Core.insertChannel(channel, image, i);
        }
      }
      boolean fast = mode == FAST;
      Imgproc.GaussianBlur(lum, temp, fast ? new Size(3, 3) : new Size(5, 5), fast ? .95 : 1.05);
      double amount = fast ? .32 : .43;
      if (tone != null) {
        // Leave flat backgrounds alone. Unsharp masking their tiny changes
        // makes display interference and JPEG noise more conspicuous.
        Core.absdiff(lum, temp, channel);
        Imgproc.threshold(channel, channel, 4, 255, Imgproc.THRESH_BINARY);
        Core.addWeighted(lum, 1 + amount, temp, -amount, 0, temp);
        temp.copyTo(lum, channel);
      } else Core.addWeighted(lum, 1 + amount, temp, -amount, 0, lum);
      if (mode == TEXT) {
        if (Core.mean(lum).val[0] < 102) Core.bitwise_not(lum, lum);
        Imgproc.resize(lum, temp, new Size(), .125, .125, Imgproc.INTER_AREA);
        Mat kernel = new Mat();
        try {
          Imgproc.dilate(temp, channel, kernel, new Point(-1, -1), 2);
        } finally {
          kernel.release();
        }
        Imgproc.GaussianBlur(channel, temp, new Size(7, 7), 1.5);
        Imgproc.resize(temp, channel, lum.size(), 0, 0, Imgproc.INTER_LINEAR);
        Core.max(channel, new Scalar(80), channel);
        Core.divide(lum, channel, lum, 255);
        lum.convertTo(lum, -1, 1.23, -49);
        Imgproc.cvtColor(lum, image, Imgproc.COLOR_GRAY2BGR);
      } else {
        Core.insertChannel(lum, image, 0);
        if (tone != null) ScreenTone.apply(image, tone);
        Imgproc.cvtColor(image, image, Imgproc.COLOR_YCrCb2BGR);
      }
    } finally {
      lum.release();
      temp.release();
      channel.release();
    }
  }
}
