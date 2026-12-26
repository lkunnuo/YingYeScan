package cn.yingye.scan;

import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.*;

class Check {
  static void run() throws Exception {
    try (TurnGate g = new TurnGate();
        ScreenFinder finder = new ScreenFinder()) {
      int captured = 0;
      long t = 10000;
      for (int n : new int[] {1, 1, 2, 2, 3, 3}) {
        Mat f = Imgcodecs.imread("turn" + n + ".jpg", 0);
        Quad q = finder.find(f, true, null);
        for (int i = 0; i < 17; i++) {
          TurnGate.Sample s = g.read(f, q);
          int status = g.update(s, q, t, false, 500);
          if (status == TurnGate.READY) {
            captured++;
            g.last = s;
            g.reset();
            System.out.println("capture " + n + " at " + t);
          }
          t += 112;
        }
        f.release();
      }
      if (captured != 3) throw new AssertionError("unexpected shots " + captured);
      System.out.println("gate PASS");
    }
  }
}
