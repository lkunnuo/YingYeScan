package cn.yingye.scan;

import java.io.*;
import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.*;

class NightTest {
  static void run() throws Exception {
    try (ScreenFinder cold = new ScreenFinder();
        ScreenFinder tracker = new ScreenFinder();
        BufferedReader reader = new BufferedReader(new FileReader("night.txt"))) {
      List<Double> timing = new ArrayList<>(), steady = new ArrayList<>();
      String line;
      Quad ref = null;
      int hit = 0, n = 0, acceptable = 0, tracked = 0, stable = 0, lost = 0;
      while ((line = reader.readLine()) != null) {
        String[] s = line.split(" ");
        double[] xy = new double[8];
        for (int i = 0; i < 8; i++) xy[i] = Double.parseDouble(s[i + 2]);
        Mat frame = Imgcodecs.imread(s[0], 0);
        try {
          CopyTest.check(!frame.empty(), s[0]);
          Quad truth = new Quad(xy);
          if (s[1].equals("white")) ref = null;
          long t = System.nanoTime();
          Quad q = cold.find(frame, true, null, Formats.AIR);
          if (!cold.complete(q)) q = null;
          double ms = (System.nanoTime() - t) / 1e6;
          timing.add(ms);
          double d = truth.diff(q);
          double first = 0, worst = 0;
          int failedAt = -1;
          for (int j = 0; j < 13; j++) {
            long v = System.nanoTime();
            Quad live = tracker.track(frame, true, ref, Formats.AIR);
            if (!tracker.complete(live)) {
              live = null;
              lost++;
            }
            if (j > 0) steady.add((System.nanoTime() - v) / 1e6);
            ref = live;
            double error = truth.diff(live);
            if (j == 0) first = error;
            if (error >= .05 && failedAt < 0) failedAt = j + 1;
            worst = Math.max(worst, error);
          }
          n++;
          if (q != null) hit++;
          if (d < .05) acceptable++;
          if (first < .05) tracked++;
          if (worst < .05) stable++;
          System.out.printf(
              Locale.US,
              "%s %s %.4f %.4f %.1f worst=%.4f failedAt=%d %s%n",
              s[0],
              s[1],
              d,
              first,
              ms,
              worst,
              failedAt,
              d >= .05 ? q + " expected " + truth : "");
        } finally {
          frame.release();
        }
      }
      Collections.sort(timing);
      Collections.sort(steady);
      System.out.println(
          "night n="
              + n
              + " detected="
              + hit
              + " within5%="
              + acceptable
              + " outside5%="
              + (hit - acceptable)
              + " noFrame="
              + (n - hit)
              + " tracked="
              + tracked
              + " stable13="
              + stable
              + " lostFrames="
              + lost);
      CopyTest.check(
          n >= 80 && acceptable == n && tracked == n && stable == n, "night edge regression");
      System.out.printf(
          Locale.US,
          "night timing first p50=%.2f p95=%.2f track p50=%.2f p95=%.2f%n",
          timing.get(n / 2),
          timing.get(n * 95 / 100),
          steady.get(steady.size() / 2),
          steady.get(steady.size() * 95 / 100));
    }
  }
}
