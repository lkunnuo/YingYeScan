package cn.yingye.scan;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.opencv.android.Utils;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

/** Creates an editable scan copy; never modifies the selected book. */
final class ScanCopy {
  static final int COLOR = 5, GRAY = 6, MONO = 7;
  static final String[] NAMES = {"彩色扫描", "净白灰度", "黑白文字"};
  static final String[] HELP = {"保留彩色图表，均衡纸面亮度", "保留灰阶，适合小字和插图", "提高黑白反差，适合纯文字打印"};

  static Quad crop(int top, int bottom, int left, int right) {
    if (top == 0 && bottom == 0 && left == 0 && right == 0) return Quad.FULL;
    if (top < 0 || bottom < 0 || left < 0 || right < 0 || top + bottom > 70 || left + right > 70)
      throw new IllegalArgumentException();
    double x = left / 100., y = top / 100., r = 1 - right / 100., b = 1 - bottom / 100.;
    return new Quad(x, y, r, y, r, b, x, b);
  }

  static String copyTitle(Library lib, String original) {
    return copyTitle(lib, original, "扫描件");
  }

  private static String copyTitle(Library lib, String original, String prefix) {
    String label = prefix + " · " + original;
    Set<String> taken = new HashSet<>();
    for (File folder : Library.dirs(lib.base))
      taken.add(Library.read(new File(folder, "title"), ""));
    if (!taken.contains(label)) return label;
    for (int i = 2; ; i++)
      if (!taken.contains(prefix + " " + i + " · " + original))
        return prefix + " " + i + " · " + original;
  }

  static String name(int style) {
    return style >= COLOR && style <= MONO ? NAMES[style - COLOR] : Vision.MODES[style];
  }

  static BitSet parse(String text, int total) {
    if (total <= 0) throw new IllegalArgumentException();
    BitSet result = new BitSet(total);
    String cleaned =
        text.trim()
            .replace('，', ',')
            .replace('、', ',')
            .replace('–', '-')
            .replace('—', '-')
            .replaceAll("\\s+", "");
    for (String part : cleaned.split(",", -1)) {
      String[] ends = part.split("-", -1);
      if (ends.length < 1 || ends.length > 2) throw new IllegalArgumentException();
      int a = Integer.parseInt(ends[0]), b = Integer.parseInt(ends[ends.length - 1]);
      if (a < 1 || b < a || b > total) throw new IllegalArgumentException();
      result.set(a - 1, b);
    }
    return result;
  }

  // Estimate local paper levels from a decimated, morphologically closed image.
  // Use smooth gain in gray mode and bounded gain in color mode to protect illustrations.
  static void filter(Mat color, int style) {
    Mat y = new Mat(),
        field = new Mat(),
        tmp = new Mat(),
        ref = new Mat(),
        kernel = new Mat(),
        mask = new Mat();
    try {
      boolean rgb = style == COLOR;
      if (rgb) {
        Imgproc.cvtColor(color, color, Imgproc.COLOR_BGR2YCrCb);
        Core.extractChannel(color, y, 0);
      } else Imgproc.cvtColor(color, y, Imgproc.COLOR_BGR2GRAY);
      if (!rgb && Core.mean(y).val[0] < 102) Core.bitwise_not(y, y);
      int longest = Math.max(y.cols(), y.rows());
      double shrink = Math.min(1, 260. / longest);
      Size tiny =
          new Size(
              Math.max(2, Math.round(y.cols() * shrink)),
              Math.max(2, Math.round(y.rows() * shrink)));
      Imgproc.resize(y, tmp, tiny, 0, 0, Imgproc.INTER_AREA);
      Imgproc.morphologyEx(tmp, field, Imgproc.MORPH_CLOSE, kernel, new Point(-1, -1), 3);
      Imgproc.dilate(field, tmp, kernel, new Point(-1, -1), 1);
      Imgproc.GaussianBlur(tmp, field, new Size(9, 9), 2.1);
      Core.max(field, new Scalar(rgb ? 155 : 85), field);
      Imgproc.resize(field, ref, y.size(), 0, 0, Imgproc.INTER_LINEAR);
      Core.divide(y, ref, tmp, rgb ? 248 : 252);
      if (rgb) Core.addWeighted(tmp, .78, y, .22, 2, tmp);
      Imgproc.GaussianBlur(tmp, ref, new Size(5, 5), .92);
      Core.addWeighted(tmp, 1.44, ref, -.44, 0, y);
      if (style == MONO) {
        int block = Math.min(101, Math.max(21, ((longest / 54) | 1)));
        Imgproc.adaptiveThreshold(
            y, mask, 255, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY, block, 15);
        Imgproc.threshold(tmp, ref, 110, 255, Imgproc.THRESH_BINARY);
        Core.bitwise_and(mask, ref, y);
      } else if (!rgb) y.convertTo(y, -1, 1.31, -61);
      else y.convertTo(y, -1, 1.075, -12);
      if (rgb) {
        Core.insertChannel(y, color, 0);
        for (int k = 1; k < 3; k++) {
          Core.extractChannel(color, y, k);
          Imgproc.GaussianBlur(y, y, new Size(5, 5), 1.04);
          Core.insertChannel(y, color, k);
        }
        Imgproc.cvtColor(color, color, Imgproc.COLOR_YCrCb2BGR);
      } else Imgproc.cvtColor(y, color, Imgproc.COLOR_GRAY2BGR);
    } finally {
      for (Mat m : new Mat[] {y, field, tmp, ref, kernel, mask}) m.release();
    }
  }

  static Bitmap preview(Library.Page p, int mode, Quad q, boolean processed) throws IOException {
    Vision.load();
    int flags =
        Math.max(p.w, p.h) > 2400 ? Imgcodecs.IMREAD_REDUCED_COLOR_2 : Imgcodecs.IMREAD_COLOR;
    Mat base = Imgcodecs.imread(p.image().getPath(), flags), img = new Mat(), rgba = new Mat();
    try {
      if (base.empty()) throw new IOException("没有可供预览的图像");
      Mat roi = region(base, q);
      try {
        double scale = Math.min(1., 1440. / Math.max(roi.cols(), roi.rows()));
        Imgproc.resize(roi, img, new Size(), scale, scale, Imgproc.INTER_AREA);
      } finally {
        roi.release();
        base.release();
      }
      if (processed) filter(img, mode);
      Imgproc.cvtColor(img, rgba, Imgproc.COLOR_BGR2RGBA);
      Bitmap bitmap = Bitmap.createBitmap(img.cols(), img.rows(), Bitmap.Config.ARGB_8888);
      Utils.matToBitmap(rgba, bitmap);
      return bitmap;
    } finally {
      base.release();
      img.release();
      rgba.release();
    }
  }

  static Mat region(Mat src, Quad q) {
    int w = src.cols(), h = src.rows();
    int x0 = Math.min(w - 1, (int) Math.round(q.x(0) * w)),
        x1 = Math.max(x0 + 1, (int) Math.round(q.x(2) * w));
    int y0 = Math.min(h - 1, (int) Math.round(q.y(0) * h)),
        y1 = Math.max(y0 + 1, (int) Math.round(q.y(2) * h));
    return src.submat(y0, y1, x0, x1);
  }

  interface Update {
    void done(int processed);
  }

  static File create(
      Library lib,
      String title,
      List<Library.Page> pages,
      int style,
      Quad crop,
      AtomicBoolean stop,
      Update update)
      throws IOException {
    return build(lib, title, pages, style, crop, stop, update, 0, null);
  }

  static File restore(
      Library lib,
      String title,
      List<Library.Page> pages,
      double aspect,
      AtomicBoolean stop,
      Update update)
      throws IOException {
    return restore(lib, title, pages, aspect, null, stop, update);
  }

  static File restore(
      Library lib,
      String title,
      List<Library.Page> pages,
      double aspect,
      BitSet selected,
      AtomicBoolean stop,
      Update update)
      throws IOException {
    if (selected != null && (selected.isEmpty() || selected.length() > pages.size()))
      throw new IOException("请检查修复页码");
    return build(
        lib, title, pages, Vision.HD, null, stop, update, Formats.validate(aspect), selected);
  }

  static String ranges(BitSet selected) {
    StringBuilder text = new StringBuilder();
    for (int i = selected.nextSetBit(0); i >= 0; ) {
      int next = selected.nextClearBit(i);
      if (text.length() > 0) text.append(',');
      text.append(i + 1);
      if (next > i + 1) text.append('-').append(next);
      i = selected.nextSetBit(next);
    }
    return text.toString();
  }

  static boolean suspect(ScreenFinder detector, File source, int rotation, Quad old, double ratio)
      throws IOException {
    if (old == null || !old.valid()) return true;
    // Keep a usable preview for smaller camera modes and imported pictures.
    // Avoid full-size decodes when checking many 12 MP originals.
    BitmapFactory.Options bounds = new BitmapFactory.Options();
    bounds.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(source.getAbsolutePath(), bounds);
    int edge = Math.max(bounds.outWidth, bounds.outHeight);
    int flags =
        edge >= 2400 || edge <= 0
            ? Imgcodecs.IMREAD_REDUCED_GRAYSCALE_8
            : edge >= 1200
                ? Imgcodecs.IMREAD_REDUCED_GRAYSCALE_4
                : edge >= 600 ? Imgcodecs.IMREAD_REDUCED_GRAYSCALE_2 : Imgcodecs.IMREAD_GRAYSCALE;
    Mat reduced =
        Imgcodecs.imread(source.getAbsolutePath(), flags | Imgcodecs.IMREAD_IGNORE_ORIENTATION);
    Mat upright = new Mat();
    try {
      if (reduced.empty()) throw new IOException("无法读取原图");
      Vision.upright(reduced, upright, rotation);
      ScreenSurface.Match m = detector.surface(upright, true, null, ratio);
      if (m == null) return false;
      Quad q = m.q;
      if (m.near && old.area() < .985 && old.diff(q) > .035) return true;
      return old.diff(q) > .095
          || old.area() < .77 * q.area()
          || (old.diff(q) > .047 && !old.encloses(q, .028));
    } finally {
      reduced.release();
      upright.release();
    }
  }

  // Inspection never writes to the library. The user can edit the suggested
  // range or cancel the dialog before creating a separate book.
  static BitSet inspect(List<Library.Page> pages, double ratio, AtomicBoolean stop, Update update)
      throws IOException {
    Vision.load();
    BitSet flagged = new BitSet();
    try (ScreenFinder detector = new ScreenFinder()) {
      for (int i = 0; i < pages.size(); i++) {
        if (stop.get()) throw new InterruptedIOException();
        Library.Page page = pages.get(i);
        if (page.review
            || (!page.partial
                && page.mode < COLOR
                && page.q != null
                && page.q.area() < .999
                && suspect(detector, page.raw, page.rotation, page.q, ratio))) flagged.set(i);
        update.done(i + 1);
      }
    }
    return flagged;
  }

  private static void keepPage(Library.Page page, Library.Page dest) throws IOException {
    // JPEG slots are immutable. Metadata is independent even on filesystems
    // where hard links are available. Editing either book replaces its slot.
    Library.linkOrCopy(page.raw, dest.raw);
    Library.linkOrCopy(page.image(), new File(dest.dir, page.image().getName()));
    Library.linkOrCopy(page.thumb(), new File(dest.dir, page.thumb().getName()));
    Files.copy(page.meta.toPath(), dest.meta.toPath());
    for (int j = 0; j < 2; j++) {
      File layer = Depth.extra(page.raw, j);
      if (layer.isFile()) Library.linkOrCopy(layer, Depth.extra(dest.raw, j));
    }
  }

  private static File build(
      Library lib,
      String title,
      List<Library.Page> pages,
      int style,
      Quad crop,
      AtomicBoolean stop,
      Update update,
      double aspect,
      BitSet selected)
      throws IOException {
    boolean restore = aspect > 0;
    if (pages.isEmpty()) throw new IOException("未选中页面");
    String id = Library.id();
    File stage = new File(lib.base, ".convert-" + id), out = new File(lib.base, id);
    if (!stage.mkdir()) throw new IOException("无法创建扫描副本");
    try {
      Library.Book b = new Library.Book(stage);
      b.rename(copyTitle(lib, title, restore ? "重新找边" : "扫描件"));
      int count = 0;
      for (Library.Page p : pages) {
        if (stop.get()) throw new InterruptedIOException();
        if (!p.ready()) throw new IOException("原文档有页面未处理完成");
        if (stage.getUsableSpace() < Math.max(64000000L, 3 * p.image().length()))
          throw new IOException("存储空间不足");
        Library.Page item = new Library.Page(new File(stage, Library.id()));
        // Immutable JPEG snapshots. The application always replaces, never edits in place.
        if (restore && selected != null && !selected.get(count)) {
          keepPage(p, item);
          item = new Library.Page(item.dir);
          if (!item.ready()) throw new IOException("未选页复制失败");
        } else if (restore) {
          if (!p.raw.isFile()) throw new IOException("缺少原图");
          Library.linkOrCopy(p.raw, item.raw);
          item.rotation = p.rotation;
          item.ratio = aspect;
          for (int j = 0; j < 2; j++) {
            File aux = Depth.extra(p.raw, j);
            if (aux.isFile()) Library.linkOrCopy(aux, Depth.extra(item.raw, j));
          }
          // Never feed the old cropped result or its coordinates back into detection.
          // Keep an unresolved full photo and label visibly clipped captures separately.
          item.render(null, true, p.mode == Vision.DEPTH ? Vision.DEPTH : Vision.HD, p.turns, true);
        } else {
          Library.linkOrCopy(p.image(), item.raw);
          item.screen = false;
          item.automatic = false;
          item.render(crop, false, style, 0, false);
        }
        b.pages.add(item);
        update.done(++count);
      }
      b.order();
      if (stop.get()) throw new InterruptedIOException();
      Files.move(stage.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE);
      return out;
    } finally {
      if (stage.exists()) Library.erase(stage);
    }
  }
}
