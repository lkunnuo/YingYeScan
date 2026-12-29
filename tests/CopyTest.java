package cn.yingye.scan;

import android.util.Size;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class CopyTest {
  static void check(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }

  static void run() throws Exception {
    check(
        ScanCopy.parse("3，1-2、3,5—7", 7).toString().equals("{0, 1, 2, 4, 5, 6}"),
        "range normalization");
    for (String bad :
        new String[] {"", "0", "-2", "2—1", "01,99999999999", "2,,3", "1-3,", "4", "1-2-3"}) {
      try {
        ScanCopy.parse(bad, 3);
        throw new AssertionError("accepted " + bad);
      } catch (IllegalArgumentException expected) {
      }
    }
    check(Formats.custom(2400, 1080) == .45, "custom orientation");
    check(Formats.index(true, Quad.PHONE) == 0, "old target");
    Size s =
        CameraProfile.choose(
            new Size[] {
              new Size(8000, 6000), new Size(4000, 3000), new Size(3200, 1800), new Size(3264, 2448)
            },
            3264,
            4. / 3,
            8500000);
    check(s.getWidth() == 3264, "low-memory size");
    Quad view = new Quad(.20, .15, .80, .14, .80, .88, .22, .85);
    Quad frame = CameraProfile.map(view, 9. / 16, .75, .75);
    check(Math.abs(frame.x(0) - .275) < 1e-8, "stream crop");
    check(CameraProfile.map(frame, .75, 9. / 16, .75).diff(view) < 1e-6, "reverse mapping");
    check(!CameraProfile.fits(Quad.FULL, .75, 9. / 16, .75), "wide photo clipped the sides");
    check(!CameraProfile.fits(Quad.FULL, 4. / 3, 16. / 9, 4. / 3), "landscape cropped the top");
    check(CameraProfile.fits(frame, .75, 9. / 16, .75), "mapped rectangle should fit");
    Quad middle = new Quad(.27, .24, .72, .27, .73, .74, .29, .76);
    for (int rotation : new int[] {0, 90, 180, 270}) {
      double sensor = CameraProfile.aspect(new Size(4000, 3000), rotation);
      for (Size pv : new Size[] {new Size(1280, 720), new Size(1280, 960), new Size(1440, 1080)}) {
        for (Size jpg :
            new Size[] {new Size(4000, 3000), new Size(3840, 2160), new Size(3200, 2400)}) {
          double from = CameraProfile.aspect(pv, rotation),
              to = CameraProfile.aspect(jpg, rotation);
          Quad mapped = CameraProfile.map(middle, from, to, sensor);
          check(CameraProfile.fits(middle, from, to, sensor), "central screen clipped");
          check(
              CameraProfile.map(mapped, to, from, sensor).diff(middle) < 1e-6, "camera round trip");
        }
      }
    }
    ByteBuffer buffer = ByteBuffer.wrap(new byte[] {0, 1, 0, 2, 0, 0, 0, 3, 0, 4, 0});
    buffer.position(1);
    byte[] data = new byte[8];
    CameraProfile.plane(buffer, 6, 2, 2, 2, data, 1, 2);
    check(Arrays.equals(data, new byte[] {0, 1, 0, 2, 0, 3, 0, 4}), "padded UV input");
    File root = Files.createTempDirectory(new File(".").toPath(), "copy-test-").toFile();
    try {
      Library library = Library.get(root);
      Library.Book source = library.current;
      for (int i = 0; i < 3; i++) {
        Library.Page page = new Library.Page(new File(source.dir, Library.id()));
        Files.copy(new File("turn" + (i + 1) + ".jpg").toPath(), page.raw.toPath());
        page.render(null, true, Vision.HD, 0, true);
        source.pages.add(page);
      }
      File oldMeta = source.pages.get(0).meta;
      Properties old = new Properties();
      try (FileInputStream in = new FileInputStream(oldMeta)) {
        old.load(in);
      }
      old.remove("ratio");
      old.remove("layers");
      try (FileOutputStream out = new FileOutputStream(oldMeta)) {
        old.store(out, null);
      }
      Collections.swap(source.pages, 0, 2);
      source.order();
      Library.Book reopened = new Library.Book(source.dir);
      check(
          reopened.pages.get(2).ratio == Quad.PHONE && reopened.pages.get(2).ready(),
          "1.0 metadata");
      check(reopened.pages.get(0).dir.equals(source.pages.get(0).dir), "saved sort");
      Map<File, byte[]> before = new HashMap<>();
      for (Library.Page p : reopened.pages)
        for (File f : p.dir.listFiles()) before.put(f, Files.readAllBytes(f.toPath()));
      AtomicBoolean stop = new AtomicBoolean();
      Quad crop = ScanCopy.crop(6, 3, 1, 1);
      try {
        ScanCopy.create(
            library,
            source.name,
            reopened.pages,
            ScanCopy.GRAY,
            crop,
            stop,
            n -> {
              if (n == 1) stop.set(true);
            });
        throw new AssertionError("cancel ignored");
      } catch (InterruptedIOException expected) {
      }
      check(library.base.listFiles().length == 1, "cancel must leave no partial document");
      stop.set(false);
      Set<String> titles = new HashSet<>();
      int runs = 0;
      for (int mode : new int[] {ScanCopy.COLOR, ScanCopy.GRAY, ScanCopy.MONO}) {
        File dir = ScanCopy.create(library, source.name, reopened.pages, mode, crop, stop, n -> {});
        Library.Book result = new Library.Book(dir);
        check(titles.add(result.name), "duplicate title");
        check(result.readyCount() == 3, "saved pages");
        for (int i = 0; i < 3; i++) {
          Library.Page p = result.pages.get(i), original = reopened.pages.get(i);
          check(p.mode == mode && p.q.diff(crop) < .0001, "saved crop + effect");
          check(
              Math.abs(p.h - .91 * original.h) < 1.01 && Math.abs(p.w - .98 * original.w) < 1.01,
              "crop pixels");
          check(
              Arrays.equals(Files.readAllBytes(p.raw.toPath()), before.get(original.image())),
              "source sequence");
        }
        try (FileOutputStream out = new FileOutputStream("scancopy-" + mode + ".pdf")) {
          PdfStream.export(out, result.snapshot(), false, null);
        }
        runs++;
      }
      for (Map.Entry<File, byte[]> f : before.entrySet())
        check(
            Arrays.equals(f.getValue(), Files.readAllBytes(f.getKey().toPath())),
            "source modified");
      Library.Book first = new Library.Book(Library.dirs(library.base)[1]);
      byte[] preserved = Files.readAllBytes(first.pages.get(0).raw.toPath());
      Library.Page initial = reopened.pages.get(0);
      initial.render(initial.q, true, Vision.TEXT, 0, false);
      initial.render(initial.q, true, Vision.HD, 1, false);
      Library.erase(reopened.dir);
      Library.Page copy = first.pages.get(0);
      check(
          Arrays.equals(preserved, Files.readAllBytes(copy.raw.toPath())),
          "copy survives source deletion");
      copy.render(copy.q, false, ScanCopy.MONO, 1, false);
      check(copy.ready(), "editable copy");
      System.out.println(
          "copy PASS styles="
              + runs
              + " pages=9 cancel=clean originals=unchanged legacy=readable crop=pass YUV=pass");
    } finally {
      Library.erase(root);
    }
  }
}
