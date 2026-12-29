package cn.yingye.scan;

import java.io.*;
import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;

public class Bench {
  public static void main(String[] args) throws Exception {
    String dir = System.getProperty("user.dir");
    System.load(dir + "/libc++_shared.so");
    System.load(dir + "/libopencv_java4.so");
    Core.setNumThreads(2);
    Vision.loaded = true;
    if (args.length > 0 && args[0].equals("surface")) {
      SurfaceTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("objects")) {
      ObjectTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("focus")) {
      FocusTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("series")) {
      SeriesTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("content")) {
      ContentTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("borders")) {
      BorderTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("active")) {
      ActiveBookTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("restore")) {
      RestoreTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("themes")) {
      ThemeTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("night")) {
      NightTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("occlusion")) {
      OcclusionTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("geometry")) {
      GeometryTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("long")) {
      LongBook.run();
      return;
    }
    if (args.length > 0 && args[0].equals("copy")) {
      CopyTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("motion")) {
      Motion.run();
      return;
    }
    if (args.length > 0 && args[0].equals("stress")) {
      Stress.run();
      return;
    }
    if (args.length > 0 && args[0].equals("depth")) {
      DepthTest.run();
      return;
    }
    if (args.length > 0 && args[0].equals("check")) {
      Check.run();
      return;
    }
    if (args.length > 0 && args[0].equals("flow")) {
      Flow.run();
      return;
    }
    System.out.println("OpenCV " + Core.VERSION + " cpus=" + Core.getNumberOfCPUs());
    ScreenFinder finder = new ScreenFinder();
    BufferedReader reader = new BufferedReader(new FileReader("cases.txt"));
    String line;
    int n = 0, found = 0, near = 0;
    double err = 0;
    List<Double> times = new ArrayList<>();
    while ((line = reader.readLine()) != null) {
      String[] s = line.split(" ");
      double[] v = new double[8];
      for (int i = 0; i < 8; i++) v[i] = Double.parseDouble(s[i + 1]);
      Quad truth = new Quad(v);
      Mat img = Imgcodecs.imread(s[0] + ".jpg", 0);
      long t = System.nanoTime();
      Quad q = finder.find(img, true, null);
      double ms = (System.nanoTime() - t) / 1e6;
      times.add(ms);
      double e = truth.diff(q);
      n++;
      if (q != null) {
        found++;
        err += e;
        if (e < .032) near++;
      }
      System.out.printf(
          Locale.US, "%s error=%.4f ms=%.1f %s%n", s[0], e, ms, e > .032 ? q + " vs " + truth : "");
      img.release();
    }
    Collections.sort(times);
    System.out.printf(
        Locale.US,
        "cases=%d detected=%d within3.2%%=%d meanMaxErr=%.4f t50=%.1f t95=%.1f%n",
        n,
        found,
        near,
        err / found,
        times.get(n / 2),
        times.get(n * 95 / 100));
    finder.close();
    if (n != 48 || near < 46 || found != 48)
      throw new AssertionError("original detection regression");
  }
}
