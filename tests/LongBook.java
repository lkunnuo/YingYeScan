package cn.yingye.scan;

import android.os.Debug;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.atomic.*;

final class LongBook {
  static void run() throws Exception {
    File lab = Files.createTempDirectory(new File(".").toPath(), "long-book-").toFile();
    try {
      Library lib = Library.get(lab);
      Library.Book book = lib.current;
      for (int i = 0; i < 100; i++) {
        Library.Page p = new Library.Page(new File(book.dir, Library.id()));
        Library.linkOrCopy(new File("page" + (i % 3) + ".jpg"), p.raw);
        p.originalPage();
        book.pages.add(p);
      }
      book.order();
      long start = System.currentTimeMillis();
      AtomicLong peak = new AtomicLong();
      File directory =
          ScanCopy.create(
              lib,
              book.name,
              book.pages,
              ScanCopy.GRAY,
              ScanCopy.crop(6, 3, 1, 1),
              new AtomicBoolean(),
              n -> {
                long bytes = Debug.getNativeHeapAllocatedSize();
                peak.set(Math.max(bytes, peak.get()));
                if (n % 15 == 0)
                  System.out.println(
                      n
                          + " pages at "
                          + (System.currentTimeMillis() - start)
                          + "ms native allocated after page "
                          + bytes / 1048576
                          + "MiB");
              });
      Library.Book result = new Library.Book(directory);
      if (result.readyCount() != 100) throw new AssertionError("missing pages");
      long converted = System.currentTimeMillis();
      try (FileOutputStream pdf = new FileOutputStream("longscan.pdf")) {
        PdfStream.export(pdf, result.snapshot(), true, null);
      }
      System.out.println(
          "PASS converted="
              + result.readyCount()
              + " timeMs="
              + (converted - start)
              + " pdfMs="
              + (System.currentTimeMillis() - converted)
              + " largestNativeBetweenPagesMiB="
              + peak.get() / 1048576);
    } finally {
      Library.erase(lab);
    }
  }
}
