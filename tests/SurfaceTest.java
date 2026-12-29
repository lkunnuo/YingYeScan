package cn.yingye.scan;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

/** Synthetic bright-screen stress tests. No camera roll or saved user book is read. */
final class SurfaceTest {
  private static void check(boolean pass, String why) {
    if (!pass) throw new AssertionError(why);
  }

  private static final Quad WRONG = new Quad(.48, .24, .82, .19, .91, .83, .47, .90);
  private static final Quad LEFT = new Quad(.055, .20, .342, .113, .369, .887, .07, .80);

  private static File fixture(File dir, String name, Quad q, boolean occluded) throws Exception {
    File f = new File(dir, name + ".jpg");
    Mat bgr = new Mat(920, 690, CvType.CV_8UC3, new Scalar(34, 30, 23));
    MatOfPoint polygon = new MatOfPoint(q.points(689, 919, 0));
    try {
      Imgproc.rectangle(bgr, new Point(336, 130), new Point(630, 763), Scalar.all(19), 5);
      Imgproc.fillConvexPoly(bgr, polygon, new Scalar(198, 190, 187));
      for (int k = 0; k < 14; k++) {
        double y = 206 + k * 34;
        Imgproc.line(bgr, new Point(77, y), new Point(171, y - 4), Scalar.all(55), 3);
      }
      if (occluded) Imgproc.circle(bgr, new Point(59, 745), 66, new Scalar(43, 69, 102), -1);
      Vision.save(bgr, f, 95);
      return f;
    } finally {
      polygon.release();
      bgr.release();
    }
  }

  private static void live(File file, boolean partial, boolean close) throws Exception {
    Mat gray = Imgcodecs.imread(file.getPath(), 0);
    try (ScreenFinder f = new ScreenFinder()) {
      Quad q = f.track(gray, true, WRONG, Quad.PHONE);
      check(
          q != null && q.valid() && f.visibleOnly() == partial && f.closeUp() == close,
          "live flags " + file.getName());
      check(f.complete(q) != partial, "partial marked ready");
      if (!partial) check(q.diff(LEFT) < .028, "wrong preview");
      check(f.surface(gray, false, null, Quad.PHONE) == null, "paper override");
    } finally {
      gray.release();
    }
  }

  static void run() throws Exception {
    File temp = Files.createTempDirectory(new File(".").toPath(), "surface-").toFile();
    try {
      File target = fixture(temp, "side", LEFT, false);
      File finger = fixture(temp, "blocked-edge", LEFT, true);
      File cropped =
          fixture(temp, "near", new Quad(.12, -.15, .86, -.13, 1.06, 1.20, .035, 1.21), false);
      File lost =
          fixture(temp, "open", new Quad(.106, .062, .438, -.033, .424, .88, .095, .81), false);
      live(target, false, false);
      live(cropped, true, true);
      live(lost, true, false);
      File page = new File(temp, "render.jpg"), thumb = new File(temp, "mini.jpg");
      for (int style : new int[] {Vision.FAST, Vision.HD}) {
        for (File f : new File[] {target, finger}) {
          Vision.Render r =
              Vision.render(f, page, thumb, WRONG, 0, true, style, true, 0, Quad.PHONE);
          check(
              !r.partial && r.corners.diff(LEFT) < .028, "stale frame or finger won " + r.corners);
        }
        Vision.Render r =
            Vision.render(cropped, page, thumb, null, 0, true, style, true, 0, Quad.PHONE);
        check(r.partial && r.near && r.w / (double) r.h > .56 && !r.screen, "close-up stretched");
        Vision.Render fixed =
            Vision.render(target, page, thumb, WRONG, 0, true, style, false, 0, Quad.PHONE);
        check(fixed.corners == WRONG && !fixed.partial, "manual lock moved");
      }
      byte[] white = new byte[480 * 640];
      Arrays.fill(white, (byte) 210);
      ScreenSurface detector = new ScreenSurface();
      check(detector.find(white, 480, 640, Quad.PHONE) == null, "blank background");
      for (int i = 124; i < 516; i++) Arrays.fill(white, i * 480 + 155, i * 480 + 325, (byte) 21);
      check(
          detector.find(white, 480, 640, Quad.PHONE) == null,
          "white desk around a smaller black screen");
      Arrays.fill(white, (byte) 7);
      check(detector.find(white, 480, 640, Quad.PHONE) == null, "black fallback");

      Library lib = Library.get(temp);
      Library.Book book = lib.current;
      for (File f : new File[] {target, finger, lost}) {
        Library.Page p = new Library.Page(new File(book.dir, Library.id()));
        Files.copy(f.toPath(), p.raw.toPath());
        p.render(f == finger ? WRONG : LEFT, true, Vision.ORIGINAL, 0, false);
        book.pages.add(p);
      }
      book.order();
      BitSet suggested = ScanCopy.inspect(book.pages, Quad.PHONE, new AtomicBoolean(), n -> {});
      check(suggested.get(1) && !suggested.get(0), "missed stale crop");
      check(ScanCopy.ranges(ScanCopy.parse("1,3-5,8", 8)).equals("1,3-5,8"), "range summary");
      AtomicBoolean cancel = new AtomicBoolean();
      BitSet selected = ScanCopy.parse("2-3", 3);
      File out = ScanCopy.restore(lib, "sample", book.pages, Quad.PHONE, selected, cancel, n -> {});
      Library.Book duplicate = new Library.Book(out);
      check(duplicate.readyCount() == 3, "unselected page lost");
      for (int j = 0; j < 3; j++) {
        Library.Page a = book.pages.get(j), b = duplicate.pages.get(j);
        check(
            Arrays.equals(Files.readAllBytes(a.raw.toPath()), Files.readAllBytes(b.raw.toPath())),
            "raw or order");
      }
      Library.Page a = book.pages.get(0), b = duplicate.pages.get(0);
      byte[] original = Files.readAllBytes(a.image().toPath());
      check(
          Arrays.equals(original, Files.readAllBytes(b.image().toPath())),
          "unselected recompressed");
      check(duplicate.pages.get(1).q.diff(LEFT) < .028, "recovery");
      Library.Page clipped = duplicate.pages.get(2);
      check(clipped.partial && clipped.q.projection != null, "saved projection");
      clipped.render(clipped.q, true, Vision.ORIGINAL, 1, false);
      check(new Library.Page(clipped.dir).partial, "forgot partial after rotate");
      clipped.render(Quad.GUIDE, true, Vision.ORIGINAL, 0, false);
      check(!new Library.Page(clipped.dir).partial, "manual crop did not clear flag");
      b.render(Quad.GUIDE, true, Vision.HD, 0, false);
      Library.erase(out);
      check(Arrays.equals(original, Files.readAllBytes(a.image().toPath())), "original edited");
      check(new Library.Book(book.dir).readyCount() == 3, "lost original book");
      System.out.println(
          "surface PASS stale / occluded corner / clipped / desk / auto-select / order / edit and"
              + " delete isolation");
    } finally {
      Library.erase(temp);
    }
  }
}
