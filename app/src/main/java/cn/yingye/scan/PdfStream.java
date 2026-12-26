package cn.yingye.scan;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

// Stream our own RGB JPEG files without decoding or recompressing. One image per page.
final class PdfStream {
  static final class Image {
    final File file;
    final int w, h;

    Image(File file, int w, int h) {
      this.file = file;
      this.w = w;
      this.h = h;
    }
  }

  interface Progress {
    void report(int count);
  }

  private final OutputStream out;
  private long count;
  private final long[] offsets;

  private PdfStream(OutputStream out, int n) {
    this.out = out;
    offsets = new long[3 + n * 3];
  }

  private void put(String s) throws IOException {
    byte[] bytes = s.getBytes(StandardCharsets.ISO_8859_1);
    out.write(bytes);
    count += bytes.length;
  }

  private void obj(int i) throws IOException {
    offsets[i] = count;
    put(i + " 0 obj\n");
  }

  private void page(Image image, int i, boolean a4, byte[] buf) throws IOException {
    int id = 3 + i * 3;
    if (image.w <= 0 || image.h <= 0 || image.file.length() <= 0) throw new IOException("页面尚未就绪");
    double s = 842.0 / Math.max(image.w, image.h);
    int w = (int) Math.round(image.w * s), h = (int) Math.round(image.h * s);
    int pageW = w, pageH = h;
    if (a4) {
      pageW = image.w > image.h ? 842 : 595;
      pageH = pageW == 595 ? 842 : 595;
      s = Math.min((pageW - 36.) / image.w, (pageH - 36.) / image.h);
      w = (int) Math.round(s * image.w);
      h = (int) Math.round(s * image.h);
    }
    obj(id);
    put(
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 "
            + pageW
            + " "
            + pageH
            + "] /Resources << /XObject << /Photo "
            + (id + 2)
            + " 0 R >> >> /Contents "
            + (id + 1)
            + " 0 R >>\nendobj\n");
    obj(id + 1);
    String content =
        "q\n"
            + w
            + " 0 0 "
            + h
            + " "
            + ((pageW - w) / 2)
            + " "
            + ((pageH - h) / 2)
            + " cm\n/Photo Do\nQ\n";
    put("<< /Length " + content.length() + " >>\nstream\n" + content + "endstream\nendobj\n");
    obj(id + 2);
    long len = image.file.length();
    put(
        "<< /Type /XObject /Subtype /Image /ColorSpace /DeviceRGB /BitsPerComponent 8 /Width "
            + image.w
            + " /Height "
            + image.h
            + " /Filter /DCTDecode /Length "
            + len
            + " >>\nstream\n");
    long before = count;
    try (InputStream in = new FileInputStream(image.file)) {
      int n;
      while ((n = in.read(buf)) != -1) {
        out.write(buf, 0, n);
        count += n;
      }
    }
    if (count - before != len) throw new IOException("页面文件已改变");
    put("\nendstream\nendobj\n");
  }

  private void write(List<Image> list, boolean a4, Progress p) throws IOException {
    if (list.isEmpty()) throw new IOException("请先添加页面");
    put("%PDF-1.4\n%âãÏÓ\n");
    obj(1);
    put("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
    obj(2);
    put("<< /Type /Pages /Count " + list.size() + " /Kids [ ");
    for (int i = 0; i < list.size(); i++) put((3 + i * 3) + " 0 R ");
    put("] >>\nendobj\n");
    byte[] buf = new byte[65536];
    for (int i = 0; i < list.size(); i++) {
      page(list.get(i), i, a4, buf);
      if (p != null) p.report(i + 1);
    }
    long xref = count;
    put("xref\n0 " + offsets.length + "\n0000000000 65535 f \n");
    for (int i = 1; i < offsets.length; i++)
      put(String.format(Locale.US, "%010d 00000 n \n", offsets[i]));
    put(
        "trailer\n<< /Size "
            + offsets.length
            + " /Root 1 0 R >>\nstartxref\n"
            + xref
            + "\n%%EOF\n");
    out.flush();
  }

  static void export(OutputStream out, List<Image> list, boolean a4, Progress p)
      throws IOException {
    new PdfStream(new BufferedOutputStream(out, 65536), list.size()).write(list, a4, p);
  }
}
