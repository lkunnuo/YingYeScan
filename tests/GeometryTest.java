package cn.yingye.scan;

import java.io.*;
import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;

final class GeometryTest {
  static void run() throws Exception {
    int covered = 0, found = 0, right = 0, n = 0;
    List<Double> errors = new ArrayList<>();
    try (BufferedReader in = new BufferedReader(new FileReader("holdout.txt"));
        ScreenFinder f = new ScreenFinder()) {
      String line;
      while ((line = in.readLine()) != null) {
        String[] values = line.split(" ");
        double ratio = Double.parseDouble(values[1]);
        boolean wide = "1".equals(values[2]);
        double[] xy = new double[8];
        for (int i = 0; i < 8; i++) xy[i] = Double.parseDouble(values[i + 4]);
        Quad truth = new Quad(xy);
        File file = new File(values[0]);
        Mat src = Imgcodecs.imread(file.getPath(), 0);
        if (src.empty()) throw new IOException("Missing " + file);
        Quad detected = f.find(src, true, null, ratio);
        src.release();
        n++;
        double error = truth.diff(detected);
        if (detected != null) found++;
        if (error <= .032) covered++;
        errors.add(error);
        // Isolate aspect correction from the error of the screen locator.
        Vision.Render s =
            Vision.render(
                file,
                new File("rectified.jpg"),
                new File("small.jpg"),
                truth,
                0,
                true,
                Vision.ORIGINAL,
                false,
                0,
                ratio);
        boolean orientation = wide ? s.w >= s.h : s.w <= s.h;
        if (orientation
            && Math.abs(Math.min(s.w, s.h) / (double) Math.max(s.w, s.h) - ratio) < .004) right++;
        if (error > .032 || !orientation)
          System.out.printf(
              Locale.US,
              "%s %.4f wide=%s dark=%s size=%dx%d orientation=%b%n",
              values[0],
              error,
              wide,
              values[3],
              s.w,
              s.h,
              orientation);
      }
    }
    Collections.sort(errors);
    System.out.printf(
        Locale.US,
        "frames=%d detected=%d within3.2%%=%d p50=%.4f p95=%.4f aspect=%d%n",
        n,
        found,
        covered,
        errors.get(n / 2),
        errors.get((95 * n) / 100),
        right);
    if (n < 120 || found < n * .94 || covered < n * .88 || right < n * .96)
      throw new AssertionError("Geometry regression");
  }
}
