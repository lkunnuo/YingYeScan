package cn.yingye.scan;

import java.io.*;
import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.*;
import org.opencv.imgproc.*;

class Flow {
  static void run() throws Exception {
    try (TurnGate g = new TurnGate();
        ScreenFinder finder = new ScreenFinder()) {
      TurnGate.Sample last = null;
      for (int n : new int[] {1, 1, 2, 3, 10, 11}) {
        Mat f = Imgcodecs.imread("turn" + n + ".jpg", 0);
        Quad q = finder.find(f, true, null);
        TurnGate.Sample s = g.read(f, q);
        System.out.println(
            "turn " + n + " diff " + s.delta(last) + " sharp " + Arrays.toString(s.sharp));
        last = s;
        f.release();
      }
    }
    List<PdfStream.Image> pages = new ArrayList<>();
    for (int n = 0; n < 3; n++) {
      File f = new File("full" + n + ".jpg"), out = new File("page" + n + ".jpg");
      if (n == 1) {
        Mat m = Imgcodecs.imread(f.getPath());
        Core.rotate(m, m, Core.ROTATE_90_COUNTERCLOCKWISE);
        Imgcodecs.imwrite("sensor.jpg", m);
        m.release();
        f = new File("sensor.jpg");
      }
      Vision.Render rr =
          Vision.render(
              f,
              out,
              new File("thumb" + n + ".jpg"),
              null,
              n == 1 ? 90 : 0,
              true,
              new int[] {1, 2, 0}[n],
              true,
              0);
      System.out.println(
          n + " size " + rr.w + "x" + rr.h + " time " + rr.processingMs + "ms q=" + rr.corners);
      pages.add(new PdfStream.Image(out, rr.w, rr.h));
    }
    try (FileOutputStream fos = new FileOutputStream("example.pdf")) {
      PdfStream.export(fos, pages, false, null);
    }
    try (FileOutputStream fos = new FileOutputStream("a4.pdf")) {
      PdfStream.export(fos, pages, true, null);
    }
    for (int i = 0; i < 4; i++) pages.addAll(new ArrayList<>(pages));
    long t = System.currentTimeMillis();
    try (FileOutputStream fos = new FileOutputStream("large.pdf")) {
      PdfStream.export(fos, pages, true, null);
    }
    System.out.println(pages.size() + " pages in " + (System.currentTimeMillis() - t) + " ms");
  }
}
