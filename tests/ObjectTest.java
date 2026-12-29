package cn.yingye.scan;

import java.io.*;
import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;

final class ObjectTest {
  static void run() throws Exception {
    int nested = 0, paper = 0, tracks = 0;
    try (ScreenFinder f = new ScreenFinder();
        BufferedReader input = new BufferedReader(new FileReader("series.txt"))) {
      String line;
      while ((line = input.readLine()) != null) {
        String[] p = line.split(" ");
        if (!p[2].equals("1") && !p[2].equals("3")) continue;
        Quad truth = new Quad(Arrays.stream(p, 3, 11).mapToDouble(Double::parseDouble).toArray());
        String name = "sheet-" + p[1] + "-" + p[2] + ".png";
        Mat image = Imgcodecs.imread(name, 0);
        try {
          CopyTest.check(!image.empty(), name);
          Quad free = f.find(image, false, null, Quad.PHONE);
          if (f.complete(free) && free.area() > .78) paper++;
          Quad smart = f.find(image, false, null, Formats.SMART);
          if (f.complete(smart) && truth.diff(smart) < .05) nested++;
          else System.out.println("nested error " + name + " primary=" + free + " smart=" + smart);
          Quad last = null;
          for (int i = 0; i < 15; i++) {
            last = f.track(image, false, last, Formats.SMART);
            if (f.complete(last) && truth.diff(last) < .05) tracks++;
          }
        } finally {
          image.release();
        }
      }
      Mat table = Imgcodecs.imread("sheet-table.png", 0);
      try {
        Quad q = f.find(table, false, null, Formats.SMART);
        CopyTest.check(f.complete(q) && q.area() > .78, "table mistaken for phone");
      } finally {
        table.release();
      }
    }
    System.out.println(
        "objects smart=" + nested + " paper=" + paper + " tracked=" + tracks + " table=full");
    CopyTest.check(nested == 6 && paper == 6 && tracks == 90, "nested display");
  }
}
