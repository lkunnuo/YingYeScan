package cn.yingye.scan;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

final class Library {
  static String id() {
    return String.format(Locale.US, "%013d", System.currentTimeMillis())
        + "-"
        + UUID.randomUUID().toString().substring(0, 8);
  }

  static void linkOrCopy(File source, File target) throws IOException {
    try {
      Files.createLink(target.toPath(), source.toPath());
    } catch (IOException | UnsupportedOperationException ignored) {
      Files.copy(source.toPath(), target.toPath());
    }
  }

  static void move(File from, File to) throws IOException {
    Files.move(
        from.toPath(),
        to.toPath(),
        StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING);
  }

  static void write(File f, byte[] data) throws IOException {
    File tmp = new File(f.getParentFile(), f.getName() + ".writing");
    try {
      try (FileOutputStream stream = new FileOutputStream(tmp)) {
        stream.write(data);
        stream.getFD().sync();
      }
      move(tmp, f);
    } finally {
      if (tmp.isFile()) tmp.delete();
    }
  }

  static void write(File f, String data) throws IOException {
    write(f, data.getBytes(StandardCharsets.UTF_8));
  }

  static String read(File f, String def) {
    try {
      return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    } catch (Exception e) {
      return def;
    }
  }

  static void erase(File f) {
    File[] children = f.listFiles();
    if (children != null) for (File child : children) erase(child);
    if (!f.delete() && f.exists()) Log.w("YingYe", "Cannot delete " + f.getName());
  }

  static File[] dirs(File folder) {
    File[] res =
        folder.listFiles(f -> f.isDirectory() && f.getName().matches("[0-9]{13}-[a-f0-9]{8}"));
    if (res == null) return new File[0];
    Arrays.sort(res);
    return res;
  }

  static String defaultName() {
    return new SimpleDateFormat("扫描 MM月dd日 HH.mm.ss", Locale.CHINA).format(new Date());
  }

  static final class Book {
    final File dir;
    final ArrayList<Page> pages = new ArrayList<>();
    String name;

    Book(File dir) {
      this.dir = dir;
      dir.mkdirs();
      name = read(new File(dir, "title"), defaultName());
      if (!new File(dir, "title").isFile())
        try {
          rename(name);
        } catch (IOException ignored) {
        }
      LinkedHashMap<String, File> existing = new LinkedHashMap<>();
      for (File d : dirs(dir)) if (new File(d, "raw.jpg").isFile()) existing.put(d.getName(), d);
      for (String key : read(new File(dir, "order"), "").split("\n")) {
        File d = existing.remove(key);
        if (d != null) pages.add(new Page(d));
      }
      for (File d : existing.values()) pages.add(new Page(d));
    }

    void rename(String title) throws IOException {
      write(new File(dir, "title"), title);
      name = title;
    }

    void order() throws IOException {
      StringBuilder sb = new StringBuilder();
      for (Page p : pages) sb.append(p.dir.getName()).append('\n');
      write(new File(dir, "order"), sb.toString());
    }

    boolean busy() {
      for (Page p : pages) if (p.busy) return true;
      return false;
    }

    int readyCount() {
      int n = 0;
      for (Page p : pages) if (p.ready()) n++;
      return n;
    }

    ArrayList<PdfStream.Image> snapshot() throws IOException {
      ArrayList<PdfStream.Image> res = new ArrayList<>();
      for (Page p : pages) {
        if (!p.ready()) throw new IOException("请先完成所有页面处理");
        res.add(new PdfStream.Image(p.image(), p.w, p.h));
      }
      return res;
    }
  }

  static final class Page {
    final File dir, raw, meta;
    volatile int mode = Vision.HD, rotation = 0, turns = 0, w = 0, h = 0, layers = 0;
    volatile boolean screen = true, automatic = true, busy;
    volatile String error = "";
    volatile boolean review, partial;
    volatile Quad q;
    volatile double ratio = Quad.PHONE;
    volatile String version = "";

    Page(File dir) {
      this.dir = dir;
      dir.mkdirs();
      raw = new File(dir, "raw.jpg");
      meta = new File(dir, "settings");
      Properties data = new Properties();
      if (meta.isFile())
        try (FileInputStream in = new FileInputStream(meta)) {
          data.load(in);
          mode = Integer.parseInt(data.getProperty("mode"));
          rotation = Integer.parseInt(data.getProperty("rot"));
          ratio =
              Formats.validate(
                  Double.parseDouble(data.getProperty("ratio", Double.toString(Quad.PHONE))));
          turns = Integer.parseInt(data.getProperty("turns"));
          screen = Boolean.parseBoolean(data.getProperty("phone"));
          automatic = Boolean.parseBoolean(data.getProperty("auto"));
          if (automatic && !screen && Boolean.parseBoolean(data.getProperty("smart")))
            ratio = Formats.SMART;
          partial = Boolean.parseBoolean(data.getProperty("partial", "false"));
          if (data.containsKey("q0")) {
            double[] p = new double[8];
            for (int i = 0; i < 8; i++) p[i] = Double.parseDouble(data.getProperty("q" + i));
            q = new Quad(p);
            if (partial && data.containsKey("project0")) {
              double[] ext = new double[8];
              for (int i = 0; i < 8; i++)
                ext[i] = Double.parseDouble(data.getProperty("project" + i, "NaN"));
              q = q.projected(ext);
            }
          }
          w = Integer.parseInt(data.getProperty("w"));
          h = Integer.parseInt(data.getProperty("h"));
          version = data.getProperty("version", "");
          layers = Integer.parseInt(data.getProperty("layers", "0"));
          review =
              Boolean.parseBoolean(
                  data.getProperty("review", "" + (screen && q != null && q.area() > .999)));
        } catch (Exception e) {
          error = "读取失败，请重新处理";
        }
    }

    File image() {
      return new File(dir, "page" + version + ".jpg");
    }

    File thumb() {
      return new File(dir, "thumb" + version + ".jpg");
    }

    boolean ready() {
      return !busy && w > 0 && h > 0 && !version.isEmpty() && image().exists();
    }

    // Imported PDF pages are already flat JPEG files. Avoid a second lossy encode.
    void originalPage() throws IOException {
      android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
      o.inJustDecodeBounds = true;
      android.graphics.BitmapFactory.decodeFile(raw.getPath(), o);
      w = o.outWidth;
      h = o.outHeight;
      if (w <= 0 || h <= 0) throw new IOException("图片无效");
      q = Quad.FULL;
      screen = false;
      automatic = false;
      mode = Vision.ORIGINAL;
      version = "A";
      linkOrCopy(raw, image());
      o.inJustDecodeBounds = false;
      o.inSampleSize = 1;
      while (Math.max(w, h) / o.inSampleSize > 540) o.inSampleSize *= 2;
      android.graphics.Bitmap bitmap = android.graphics.BitmapFactory.decodeFile(raw.getPath(), o);
      if (bitmap == null) throw new IOException("无法显示图片");
      try (FileOutputStream out = new FileOutputStream(thumb())) {
        if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out))
          throw new IOException("无法保存预览");
      } finally {
        bitmap.recycle();
      }
      save();
    }

    void save() throws IOException {
      Properties d = new Properties();
      d.setProperty("mode", "" + mode);
      d.setProperty("rot", "" + rotation);
      d.setProperty("ratio", Double.toString(ratio));
      if (ratio == Formats.SMART) d.setProperty("smart", "true");
      d.setProperty("turns", "" + turns);
      d.setProperty("phone", "" + screen);
      d.setProperty("auto", "" + automatic);
      d.setProperty("w", "" + w);
      d.setProperty("h", "" + h);
      d.setProperty("version", version);
      d.setProperty("layers", "" + layers);
      d.setProperty("review", "" + review);
      if (partial) d.setProperty("partial", "true");
      if (q != null) for (int i = 0; i < 8; i++) d.setProperty("q" + i, "" + q.p[i]);
      if (partial && q != null && q.projection != null)
        for (int i = 0; i < 8; i++)
          d.setProperty("project" + i, Double.toString(q.projection.p[i]));
      ByteArrayOutputStream stream = new ByteArrayOutputStream();
      d.store(stream, null);
      write(meta, stream.toByteArray());
    }

    void render(Quad corners, boolean phone, int style, int rotationSteps, boolean find)
        throws IOException {
      String next = version.equals("A") ? "B" : "A";
      File newImage = new File(dir, "page" + next + ".jpg"),
          newThumb = new File(dir, "thumb" + next + ".jpg");
      // An old slot can still be linked to the unmodified input of a scan copy.
      Files.deleteIfExists(newImage.toPath());
      Files.deleteIfExists(newThumb.toPath());
      Vision.Render r;
      File oldImage = image(), oldThumb = thumb();
      // Publish a new slot only once both JPEGs and the metadata are durable.
      // A failed edit leaves the previous render selected and exportable.
      try {
        r =
            Vision.render(
                raw,
                newImage,
                newThumb,
                corners,
                rotation,
                phone,
                style,
                find,
                rotationSteps,
                ratio);
        Page candidate = new Page(dir);
        candidate.mode = style;
        candidate.rotation = rotation;
        candidate.ratio = r.ratio;
        candidate.q = r.corners;
        candidate.screen = r.screen;
        candidate.turns = rotationSteps;
        candidate.automatic = false;
        candidate.w = r.w;
        candidate.h = r.h;
        candidate.layers = r.layers;
        // Keep an unresolved full page marked through filters and rotation.
        candidate.partial = r.partial || (partial && !find && corners == q);
        candidate.review =
            !candidate.partial && (find || review && corners == q) && r.corners.area() > .999;
        candidate.version = next;
        candidate.save();
      } catch (IOException | RuntimeException | OutOfMemoryError ex) {
        newImage.delete();
        newThumb.delete();
        if (meta.isFile()) ratio = new Page(dir).ratio;
        throw ex;
      }
      partial = r.partial || (partial && !find && corners == q);
      review = !partial && (find || review && corners == q) && r.corners.area() > .999;
      q = r.corners;
      ratio = r.ratio;
      screen = r.screen;
      mode = style;
      turns = rotationSteps;
      automatic = false;
      w = r.w;
      h = r.h;
      layers = r.layers;
      version = next;
      error = "";
      oldImage.delete();
      oldThumb.delete();
      Log.i(
          "YingYe",
          "render ms="
              + r.processingMs
              + " output="
              + w
              + "x"
              + h
              + " mode="
              + style
              + " layers="
              + layers);
    }
  }

  private static Library instance;

  static synchronized Library get(File root) {
    if (instance == null) instance = new Library(root);
    return instance;
  }

  final File base;
  final ExecutorService io = Executors.newSingleThreadExecutor();
  final ExecutorService render = Executors.newSingleThreadExecutor();
  final ExecutorService thumbs = Executors.newSingleThreadExecutor();
  final AtomicInteger queued = new AtomicInteger();
  private final Map<String, Book> cache = new HashMap<>();
  Book current;
  volatile Runnable changed;

  private Library(File root) {
    base = new File(root, "books");
    base.mkdirs();
    File[] stalePdf =
        new File(root.getParentFile(), "cache")
            .listFiles(
                f ->
                    f.isFile()
                        && f.getName().startsWith("pdf-source-")
                        && f.getName().endsWith(".tmp"));
    if (stalePdf != null) for (File f : stalePdf) io.execute(f::delete);
    // A process that was killed mid-conversion left only a private staging directory.
    File[] temp =
        base.listFiles(
            f -> f.isDirectory() && f.getName().matches("[.]convert-[0-9]{13}-[a-f0-9]{8}"));
    if (temp != null) for (File stage : temp) io.execute(() -> erase(stage));
    File[] all = dirs(base);
    String last = activeName(root, all);
    for (File f : all) if (f.getName().equals(last)) current = open(f);
    if (current == null) current = all.length == 0 ? newBook() : open(all[all.length - 1]);
  }

  // After abrupt power loss an earlier build could leave the new id synced
  // in the staging file, with the previous rename missing from the directory.
  // Accept only a complete id of an existing book, never a path from the file.
  static String activeName(File root, File[] books) {
    File active = new File(root, "active"), pending = new File(root, "active.writing");
    if (pending.isFile() && pending.lastModified() >= active.lastModified()) {
      String next = read(pending, "");
      for (File dir : books) if (dir.getName().equals(next)) return next;
    }
    return read(active, "");
  }

  private void rememberBook(String name) throws IOException, ErrnoException {
    File root = base.getParentFile(), active = new File(root, "active");
    if (!new File(root, "active.writing").exists() && name.equals(read(active, ""))) return;
    write(active, name);
    // Sync the rename too, only when changing books. Never block a capture
    // or a preview frame on this extra directory sync.
    FileDescriptor directory = Os.open(root.getPath(), OsConstants.O_RDONLY, 0);
    try {
      Os.fsync(directory);
    } finally {
      Os.close(directory);
    }
  }

  Book open(File f) {
    Book b = cache.get(f.getName());
    if (b == null) {
      b = new Book(f);
      cache.put(f.getName(), b);
    }
    current = b;
    try {
      rememberBook(f.getName());
    } catch (IOException | ErrnoException e) {
      Log.w("YingYe", "active", e);
    }
    return b;
  }

  void remove(Book owner, File dir) {
    if (owner != current || dir.equals(current.dir)) throw new IllegalStateException();
    cache.remove(dir.getName());
    erase(dir);
  }

  Book newBook() {
    return open(new File(base, id()));
  }

  void notifyChange() {
    Runnable r = changed;
    if (r != null) r.run();
  }

  void submit(Page p, Quad q, boolean phone, int mode, int turns, boolean auto) {
    if (p.busy) return;
    p.busy = true;
    p.error = "";
    queued.incrementAndGet();
    runRender(p, q, phone, mode, turns, auto);
  }

  void runRender(Page p, Quad q, boolean phone, int mode, int turns, boolean auto) {
    render.execute(
        () -> {
          try {
            android.os.Process.setThreadPriority(8);
            Vision.load();
            p.render(q, phone, mode, turns, auto);
          } catch (Exception | OutOfMemoryError e) {
            Log.e("YingYe", "render", e);
            p.error = "处理失败，轻点重试";
          } finally {
            p.busy = false;
            queued.decrementAndGet();
            notifyChange();
          }
        });
  }

  Page add(
      Book book,
      byte[] data,
      Quad q,
      int rot,
      boolean phone,
      int mode,
      boolean auto,
      byte[][] extra,
      double ratio) {
    Page p = new Page(new File(book.dir, id()));
    p.screen = phone;
    p.rotation = rot;
    p.ratio = ratio;
    p.q = q;
    p.mode = mode;
    p.automatic = auto;
    p.busy = true;
    book.pages.add(p);
    queued.incrementAndGet();
    io.execute(
        () -> {
          try {
            p.save();
            write(p.raw, data);
            if (extra != null)
              for (int i = 0; i < extra.length; i++)
                if (extra[i] != null) {
                  try {
                    write(Depth.extra(p.raw, i), extra[i]);
                  } catch (IOException e) {
                    Log.w("YingYe", "save extra", e);
                  }
                }
            runRender(p, q, phone, mode, 0, auto);
          } catch (Exception e) {
            Log.e("YingYe", "write", e);
            p.error = "保存失败，请检查空间";
            p.busy = false;
            queued.decrementAndGet();
            notifyChange();
          }
        });
    return p;
  }

  void recover(Book b) {
    for (Page p : b.pages)
      if (!p.ready() && !p.busy && p.error.isEmpty())
        submit(p, p.q, p.screen, p.mode, p.turns, p.automatic);
  }
}
