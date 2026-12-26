package cn.yingye.scan;

import java.io.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.*;
import org.opencv.imgproc.*;

class DepthTest {
  static void run() throws Exception {
    File base = new File("base.jpg");
    for (int mode : new int[] {Vision.HD, Vision.DEPTH}) {
      File dst = new File(mode == Vision.DEPTH ? "deep.jpg" : "single.jpg");
      Vision.Render r =
          Vision.render(base, dst, new File("thumbnail.jpg"), null, 0, true, mode, true, 0);
      System.out.println(
          "mode "
              + mode
              + " size "
              + r.w
              + "x"
              + r.h
              + " layers="
              + r.layers
              + " in "
              + r.processingMs
              + " ms");
      if (mode == Vision.DEPTH && r.layers == 0) throw new AssertionError("no layer accepted");
    }
    Mat a = Imgcodecs.imread("turn1.jpg", 0), b = Imgcodecs.imread("turn2.jpg", 0);
    try (ScreenFinder finder = new ScreenFinder()) {
      Quad q = finder.find(a, true, null);
      Mat x = new Mat(), y = new Mat();
      Vision.warp(a, x, q, 0, 240, 522, Imgproc.INTER_LINEAR);
      Vision.warp(b, y, q, 0, 240, 522, Imgproc.INTER_LINEAR);
      Mat m = Depth.registration(x, y);
      if (m != null) {
        m.release();
        throw new AssertionError("different page accepted");
      } else System.out.println("different page rejected");
      x.release();
      y.release();
    }
    a.release();
    b.release();
  }
}
