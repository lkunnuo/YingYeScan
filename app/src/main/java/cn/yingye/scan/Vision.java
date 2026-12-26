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
    MatOfPoint2f from = new MatOfPoint2f(q.points(src.cols() - 1, src.rows() - 1, rotation));
    MatOfPoint2f to = new MatOfPoint2f(Quad.FULL.points(ww - 1, hh - 1, 0));
    Mat trans = Imgproc.getPerspectiveTransform(from, to);
    try {
      // REFLECT_101 gives a continuous edge at the border and keeps this path
      // compatible with ARM emulators that advertise incomplete SVE support.
      Imgproc.warpPerspective(
          src, dst, trans, new Size(ww, hh), interpolation, Core.BORDER_REFLECT_101, Scalar.all(0));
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
    Mat small = new Mat(), gray = new Mat(), upright = new Mat();
    try (ScreenFinder f = new ScreenFinder()) {
      double scale = Math.min(1, 920. / Math.max(src.cols(), src.rows()));
      Imgproc.resize(src, small, new Size(), scale, scale, Imgproc.INTER_LINEAR);
      Imgproc.cvtColor(small, gray, Imgproc.COLOR_BGR2GRAY);
      upright(gray, upright, rotation);
      return f.find(upright, screen, hint, ratio);
    } finally {
      small.release();
      gray.release();
      upright.release();
    }
  }

  static final class Render {
    Quad corners;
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
      Quad q = hint;
      if (auto && (mode != FAST || q == null)) {
        Quad detected = detect(src, rotation, screen, hint, ratio);
        if (detected != null && (q == null || q.diff(detected) < .085)) q = detected;
      }
      if (q == null || !q.valid()) q = Quad.FULL;
      double w = Math.max(q.length(0, width, height), q.length(2, width, height));
      double h = Math.max(q.length(1, width, height), q.length(3, width, height));
      if (screen && q.area() < .992) {
        boolean portrait = q.planeAspect(width, height) <= 1;
        double r = portrait ? ratio : 1 / ratio;
        // Preserve detail from the most resolved edge while limiting enlargement.
        double a = Math.min(Math.max(w, h * r), Math.min(w, h * r) * 1.38);
        w = a;
        h = w / r;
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
      int used = mode == DEPTH ? Depth.combine(result, srcFile, q, rotation, screen, ratio) : 0;
      if (mode == TEXT || mode == HD || mode == DEPTH) enhance(result, mode);
      if (mode >= ScanCopy.COLOR) ScanCopy.filter(result, mode);
      if (turns % 4 != 0) upright(result, result, (turns % 4) * 90);
      save(result, out, mode == FAST ? 89 : 95);
      double factor = Math.min(1, 360. / Math.max(result.rows(), result.cols()));
      Imgproc.resize(result, small, new Size(), factor, factor, Imgproc.INTER_AREA);
      save(small, thumb, 85);
      Render r = new Render();
      r.w = result.cols();
      r.h = result.rows();
      r.corners = q;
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
    Mat lum = new Mat(), temp = new Mat(), channel = new Mat();
    try {
      if (mode == TEXT) Imgproc.cvtColor(image, lum, Imgproc.COLOR_BGR2GRAY);
      else {
        Imgproc.cvtColor(image, image, Imgproc.COLOR_BGR2YCrCb);
        Core.extractChannel(image, lum, 0);
        // Keep the luma strokes intact. Suppress high-frequency colour beating.
        for (int i = 1; i < 3; i++) {
          Core.extractChannel(image, channel, i);
          Imgproc.resize(channel, temp, new Size(), .5, .5, Imgproc.INTER_AREA);
          Imgproc.GaussianBlur(temp, temp, new Size(3, 3), .75);
          Imgproc.resize(temp, channel, image.size(), 0, 0, Imgproc.INTER_LINEAR);
          Core.insertChannel(channel, image, i);
        }
      }
      Imgproc.GaussianBlur(lum, temp, new Size(5, 5), 1.05);
      Core.addWeighted(lum, 1.43, temp, -.43, 0, lum);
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
        Imgproc.cvtColor(image, image, Imgproc.COLOR_YCrCb2BGR);
      }
    } finally {
      lum.release();
      temp.release();
      channel.release();
    }
  }
}
