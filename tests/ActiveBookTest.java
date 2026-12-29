package cn.yingye.scan;

import java.io.*;
import java.nio.file.*;

/** Recreate a force-stopped emulator's directory state without a real book or activity. */
final class ActiveBookTest {
  static void run() throws Exception {
    File root = Files.createTempDirectory(new File(".").toPath(), "active-").toFile();
    try {
      File books = new File(root, "books");
      File a = new File(books, Library.id()), b = new File(books, Library.id());
      new Library.Book(a);
      new Library.Book(b);
      File active = new File(root, "active"), pending = new File(root, "active.writing");
      Library.write(active, a.getName());
      File[] list = Library.dirs(books);
      for (String invalid :
          new String[] {"", b.getName().substring(0, 11), Library.id(), "../" + b.getName()}) {
        Library.write(pending, invalid);
        CopyTest.check(Library.activeName(root, list).equals(a.getName()), "invalid staged name");
      }
      Library.write(pending, b.getName());
      CopyTest.check(pending.setLastModified(active.lastModified() - 60000), "stale setup");
      CopyTest.check(Library.activeName(root, list).equals(a.getName()), "stale stage");
      CopyTest.check(pending.setLastModified(active.lastModified() + 1000), "fresh setup");
      Library lib = Library.get(root);
      CopyTest.check(lib.current.dir.equals(b), "interrupted active book");
      CopyTest.check(
          !pending.exists() && Library.read(active, "").equals(b.getName()),
          "commit recovered name");
      lib.open(a);
      CopyTest.check(Library.read(active, "").equals(a.getName()), "return to old book");
      Library.Book c = lib.newBook();
      CopyTest.check(
          Library.read(active, "").equals(c.dir.getName()) && !pending.exists(), "new selection");
      CopyTest.check(Library.dirs(books).length == 3, "unexpected books created");
      System.out.println("active PASS staged=restored invalid=4 stale=ignored switch=ok new=ok");
    } finally {
      Library.erase(root);
    }
  }
}
