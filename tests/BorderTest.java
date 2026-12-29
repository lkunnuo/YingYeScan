package cn.yingye.scan;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

/** Desk lines, tilted screens, changing content and a misleading old preview rectangle. */
final class BorderTest {
  // False screen from the original synthetic failure. The right corner follows the keyboard.
  private static final Quad DESK =
      new Quad(.16563, .12827, .797, .06223, .88563, .93914, .38934, .93914);
  private static final Quad CARD = new Quad(.31, .22, .72, .16, .75, .49, .36, .54);

  private static boolean whole(Quad q, Quad expected, Quad witnesses) {
    return expected.diff(q) < .05 && q.encloses(witnesses, .002);
  }

  // Test spots close to the first/last line as well as the coordinate error.
  private static Quad witnesses(Quad truth) {
    MatOfPoint2f src = new MatOfPoint2f(Quad.FULL.points(404, 879, 0));
    MatOfPoint2f dst = new MatOfPoint2f(truth.points(1, 1, 0));
    MatOfPoint2f marks =
        new MatOfPoint2f(
            new Point(44, 15), new Point(360, 15), new Point(360, 864), new Point(44, 864));
    Mat transform = Imgproc.getPerspectiveTransform(src, dst);
    try {
      Core.perspectiveTransform(marks, marks, transform);
      double[] m = new double[8];
      int i = 0;
      for (Point p : marks.toArray()) {
        m[i++] = p.x;
        m[i++] = p.y;
      }
      return new Quad(m);
    } finally {
      src.release();
      dst.release();
      marks.release();
      transform.release();
    }
  }

  static void run() throws Exception {
    File dir = Files.createTempDirectory(new File(".").toPath(), "borders-").toFile();
    File page = new File(dir, "page.jpg"), thumb = new File(dir, "thumb.jpg");
    int cold = 0,
        good = 0,
        saved = 0,
        recovered = 0,
        shots = 0,
        badShots = 0,
        trials = 0,
        maxWait = 0;
    try (BufferedReader in = new BufferedReader(new FileReader("borders.txt"));
        ScreenFinder still = new ScreenFinder()) {
      Quad truth =
          new Quad(
              Arrays.stream(in.readLine().split(" ")).mapToDouble(Double::parseDouble).toArray());
      Quad marks = witnesses(truth);
      String line;
      while ((line = in.readLine()) != null) {
        String name = line.split(" ")[0];
        Mat frame = Imgcodecs.imread(name, Imgcodecs.IMREAD_GRAYSCALE);
        try {
          CopyTest.check(!frame.empty(), name);
          for (boolean phone : new boolean[] {true, false}) {
            Quad q = still.find(frame, phone, null, Formats.AIR);
            cold++;
            if (still.complete(q) && whole(q, truth, marks)) good++;
            else
              System.out.println(
                  "cold " + name + " phone=" + phone + " err=" + truth.diff(q) + " " + q);
          }
          for (Quad hint : new Quad[] {DESK, CARD, truth}) {
            Vision.Render result =
                Vision.render(
                    new File(name), page, thumb, hint, 0, true, Vision.HD, true, 0, Formats.AIR);
            if (whole(result.corners, truth, marks)
                && Math.abs(result.w / (double) result.h - Formats.AIR) < .006) saved++;
            else
              System.out.println(
                  "saved "
                      + name
                      + " "
                      + (hint == DESK ? "desk" : hint == CARD ? "card" : "correct")
                      + " err="
                      + truth.diff(result.corners)
                      + " "
                      + result.corners);
          }
          Vision.Render locked =
              Vision.render(
                  new File(name), page, thumb, CARD, 0, true, Vision.HD, false, 0, Formats.AIR);
          CopyTest.check(locked.corners.diff(CARD) < 1e-7, "manual crop replaced");
          if (name.endsWith("-gradient.jpg") || name.endsWith("-black.jpg")) {
            for (Quad first : new Quad[] {null, truth, DESK}) {
              trials++;
              try (ScreenFinder live = new ScreenFinder();
                  TurnGate gate = new TurnGate()) {
                Quad prior = first;
                int stableAt = 0, captured = 0;
                for (int i = 1; i <= 15; i++) {
                  long now = 10000 + i * 110;
                  Quad found = live.track(frame, true, prior, Formats.AIR);
                  if (!live.complete(found)) {
                    prior = null;
                    stableAt = 0;
                    gate.missed(frame, now);
                    continue;
                  }
                  if (found.diff(prior) < .024)
                    found = prior.blend(found, found.diff(prior) < .006 ? .19 : .63);
                  prior = found;
                  boolean ok = whole(found, truth, marks);
                  if (!ok) stableAt = 0;
                  else if (stableAt == 0) stableAt = i;
                  TurnGate.Sample s = gate.read(frame, found);
                  if (gate.update(s, found, now, false, 500) == TurnGate.READY && !s.dark()) {
                    if (!ok) badShots++;
                    captured++;
                    gate.last = s;
                    gate.reset();
                  }
                }
                if (stableAt > 0 && stableAt <= 7) {
                  recovered++;
                  maxWait = Math.max(maxWait, stableAt);
                }
                if (captured == 1) shots++;
                if (stableAt == 0 || captured != 1)
                  System.out.println(
                      "tracking "
                          + name
                          + " at="
                          + stableAt
                          + " captures="
                          + captured
                          + " prior="
                          + first);
              }
            }
          }
        } finally {
          frame.release();
        }
      }
      System.out.println(
          "borders cold="
              + good
              + "/"
              + cold
              + " saved="
              + saved
              + "/"
              + cold * 3 / 2
              + " recovered="
              + recovered
              + "/"
              + trials
              + " maxFrame="
              + maxWait
              + " once="
              + shots
              + " badShots="
              + badShots);
      CopyTest.check(
          cold == 48
              && good == cold
              && saved == 72
              && trials == 36
              && recovered == trials
              && shots == trials
              && badShots == 0,
          "screen border regression");
    } finally {
      Library.erase(dir);
    }
  }
}
