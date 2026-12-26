package cn.yingye.scan;

import android.graphics.BitmapFactory;
import java.io.*;
import java.util.*;

class Stress {
  static void run() throws Exception {
    List<PdfStream.Image> pages = new ArrayList<>();
    PdfStream.Image[] images = new PdfStream.Image[2];
    String[] inputs = {"deep.jpg", "single.jpg"};
    for (int i = 0; i < 2; i++) {
      File f = new File(inputs[i]);
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(f.getPath(), o);
      images[i] = new PdfStream.Image(f, o.outWidth, o.outHeight);
    }
    for (int k = 0; k < 120; k++) pages.add(images[k % 2]);
    long start = System.currentTimeMillis();
    try (FileOutputStream out = new FileOutputStream("stress.pdf")) {
      PdfStream.export(out, pages, false, null);
    }
    System.out.println(
        "streamed " + pages.size() + " pages in " + (System.currentTimeMillis() - start) + "ms");
  }
}
