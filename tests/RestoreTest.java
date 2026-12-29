package cn.yingye.scan;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.opencv.core.*;

final class RestoreTest {
  static void run() throws Exception {
    File root = Files.createTempDirectory(new File(".").toPath(), "restore-").toFile();
    try {
      Library lib = Library.get(root);
      Library.Book b = lib.current;
      Quad partial = new Quad(.40, .21, .63, .21, .63, .45, .40, .45);
      String[] files = {"night-00-gradient.jpg", "night-00-black.jpg", "night-00-white.jpg", null};
      for (String path : files) {
        Library.Page item = new Library.Page(new File(b.dir, Library.id()));
        if (path == null) {
          Mat flat = Mat.zeros(640, 480, CvType.CV_8UC3);
          try {
            Vision.save(flat, item.raw, 94);
          } finally {
            flat.release();
          }
        } else Files.copy(new File(path).toPath(), item.raw.toPath());
        item.render(partial, false, Vision.ORIGINAL, 0, false);
        b.pages.add(item);
      }
      b.order();
      Map<File, byte[]> before = new HashMap<>();
      for (Library.Page page : b.pages)
        for (File f : page.dir.listFiles()) before.put(f, Files.readAllBytes(f.toPath()));
      CopyTest.check(Vision.select(partial, Quad.GUIDE) == Quad.GUIDE, "restore enclosing region");
      CopyTest.check(Vision.select(Quad.GUIDE, partial) == Quad.GUIDE, "reject partial");
      File empty = b.pages.get(3).raw;
      File stalePage = new File(root, "stale.jpg"), staleThumb = new File(root, "stale-mini.jpg");
      Vision.Render stale =
          Vision.render(
              empty, stalePage, staleThumb, Quad.GUIDE, 0, true, Vision.HD, true, 0, Formats.AIR);
      CopyTest.check(stale.corners == Quad.FULL, "stale preview cropped a featureless photo");
      Vision.Render manual =
          Vision.render(
              empty, stalePage, staleThumb, Quad.GUIDE, 0, true, Vision.HD, false, 0, Formats.AIR);
      CopyTest.check(manual.corners == Quad.GUIDE, "locked crop must survive a dark frame");
      AtomicBoolean cancel = new AtomicBoolean(false);
      try {
        ScanCopy.restore(lib, b.name, b.pages, Formats.AIR, cancel, count -> cancel.set(true));
        throw new AssertionError("cancel");
      } catch (InterruptedIOException expected) {
      }
      CopyTest.check(lib.base.listFiles().length == 1, "staging cleanup");
      cancel.set(false);
      File out = ScanCopy.restore(lib, b.name, b.pages, Formats.AIR, cancel, n -> {});
      Library.Book restored = new Library.Book(out);
      CopyTest.check(restored.readyCount() == 4, "order");
      for (int i = 0; i < 4; i++) {
        Library.Page p = restored.pages.get(i);
        CopyTest.check(
            Arrays.equals(before.get(b.pages.get(i).raw), Files.readAllBytes(p.raw.toPath())),
            "raw preserved");
        if (i == 3) CopyTest.check(p.review && p.q.area() > .999, "fallback full");
        else
          CopyTest.check(
              !p.review
                  && Math.abs(p.w / (double) p.h - Formats.AIR) < .005
                  && p.q.area() > partial.area() * 2,
              "recovered screen " + i);
      }
      Library.Page pending = restored.pages.get(3);
      pending.render(pending.q, pending.screen, Vision.ORIGINAL, 1, false);
      CopyTest.check(new Library.Page(pending.dir).review, "rotation lost review");
      pending.render(pending.q, pending.screen, Vision.HD, 1, false);
      CopyTest.check(pending.review, "style lost review");
      pending.render(Quad.GUIDE, true, Vision.HD, 1, false);
      CopyTest.check(!new Library.Page(pending.dir).review, "manual correction left review");
      Library.Page imported = restored.pages.get(0);
      imported.screen = false;
      imported.automatic = true;
      imported.ratio = Formats.SMART;
      imported.save();
      imported = new Library.Page(imported.dir);
      CopyTest.check(imported.ratio == Formats.SMART, "pending smart import");
      imported.render(null, false, Vision.HD, 0, true);
      CopyTest.check(
          imported.screen && !imported.review && imported.ratio > .35 && imported.ratio < .59,
          "smart screen");
      CopyTest.check(new Library.Page(imported.dir).ratio == imported.ratio, "save inferred ratio");
      CopyTest.check(Formats.infer(Quad.FULL, 210, 297) == 0, "A4 misclassified");
      CopyTest.check(
          Formats.index(true, Formats.AIR) == 1 && Formats.index(true, Quad.PHONE) == 0,
          "screen presets");
      Library.erase(out);
      for (Map.Entry<File, byte[]> e : before.entrySet())
        CopyTest.check(
            Arrays.equals(e.getValue(), Files.readAllBytes(e.getKey().toPath())),
            "original changed");
      System.out.println(
          "restore PASS full=3 review=1 cancel=clean original unchanged after deleting copy");
    } finally {
      Library.erase(root);
    }
  }
}
