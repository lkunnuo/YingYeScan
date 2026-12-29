package cn.yingye.scan;

import java.io.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

final class OcclusionTest {
  private static int settle(TurnGate gate, TurnGate.Sample sample) {
    gate.clear();
    int state = 0;
    for (int i = 0; i < 10; i++)
      state = gate.update(sample, sample.shape, 10000 + i * 100, false, 500);
    return state;
  }

  private static void insets() throws IOException {
    int accepted = 0, rejected = 0, blocked = 0, n = 0;
    try (BufferedReader reader = new BufferedReader(new FileReader("cards.txt"));
        TurnGate gate = new TurnGate();
        ScreenFinder finder = new ScreenFinder()) {
      String line;
      while ((line = reader.readLine()) != null) {
        String[] fields = line.split(" ");
        double[] xy = new double[8];
        for (int i = 0; i < 8; i++) xy[i] = Double.parseDouble(fields[i + 1]);
        Quad truth = new Quad(xy);
        Mat frame = Imgcodecs.imread(fields[0], Imgcodecs.IMREAD_GRAYSCALE);
        try {
          CopyTest.check(!frame.empty(), fields[0]);
          for (boolean videoRange : new boolean[] {false, true}) {
            if (videoRange) frame.convertTo(frame, -1, 219. / 255, 16);
            for (boolean phone : new boolean[] {false, true}) {
              n++;
              Quad q = finder.track(frame, phone, null, Formats.AIR);
              if (!finder.complete(q)) {
                rejected++;
                continue;
              }
              int state = settle(gate, gate.read(frame, q));
              if (state == TurnGate.BLOCKED) blocked++;
              if (state == TurnGate.READY && q.diff(truth) < .06) accepted++;
              else
                System.out.println(
                    "inset error "
                        + fields[0]
                        + " video="
                        + videoRange
                        + " phone="
                        + phone
                        + " state="
                        + state
                        + " diff="
                        + q.diff(truth));
            }
          }
        } finally {
          frame.release();
        }
      }
    }
    System.out.println(
        "insets n="
            + n
            + " readyWithin6%="
            + accepted
            + " rejected="
            + rejected
            + " blocked="
            + blocked);
    CopyTest.check(n == 160 && accepted >= n * .93 && blocked == 0, "inset content");
  }

  static void run() throws IOException {
    insets();
    int checked = 0, insetBlocked = 0;
    try (TurnGate gate = new TurnGate();
        ScreenFinder finder = new ScreenFinder()) {
      for (int side = 0; side < 4; side++)
        for (int level : new int[] {6, 42, 140, 242}) {
          Mat frame = new Mat(640, 480, CvType.CV_8UC1, new Scalar(142));
          try {
            Imgproc.rectangle(frame, new Point(109, 45), new Point(371, 595), new Scalar(7), -1);
            Imgproc.rectangle(
                frame, new Point(118, 55), new Point(362, 585), new Scalar(level), -1);
            for (int y = 100; y < 550; y += 42)
              Imgproc.putText(
                  frame, "Read 123", new Point(147, y), 0, .85, new Scalar(255 - level), 2);
            // The pictured hand and its reflection touch the inside of the display,
            // but do not cover the bezel or cross out into the background.
            Point[] tip = {
              new Point(240, 55), new Point(362, 320), new Point(240, 585), new Point(118, 320)
            };
            Point[] out = {
              new Point(240, 0), new Point(460, 320), new Point(240, 632), new Point(10, 320)
            };
            Point center = new Point(238, 296);
            Imgproc.rectangle(frame, new Point(175, 203), new Point(313, 400), new Scalar(153), -1);
            for (int j = -1; j <= 1; j++) {
              int step = 8 * j;
              Imgproc.line(
                  frame,
                  new Point(237 + step, 296 + step),
                  new Point(
                      tip[side].x * .8 + center.x * .2 + step,
                      tip[side].y * .8 + center.y * .2 + step),
                  new Scalar(152),
                  18);
            }
            // Include a flat region right up to the display edge, with the rim intact.
            Imgproc.line(frame, tip[side], center, new Scalar(154), 36);
            Imgproc.rectangle(frame, new Point(113, 50), new Point(367, 590), new Scalar(7), 8);
            Quad q =
                new Quad(
                    118. / 479,
                    55. / 639,
                    362. / 479,
                    55. / 639,
                    362. / 479,
                    585. / 639,
                    118. / 479,
                    585. / 639);
            TurnGate.Sample content = gate.read(frame, q);
            CopyTest.check(
                settle(gate, content) == TurnGate.READY,
                "photograph interrupted " + side + " " + level);
            Quad located = finder.find(frame, true, null);
            CopyTest.check(
                q.diff(located) < .05, "wrong edge on photo " + side + " " + level + " " + located);
            CopyTest.check(
                settle(gate, gate.read(frame, located)) == TurnGate.READY,
                "blocked content with detected edges");
            // The preview can be a little too far inside a displayed picture.
            // A continuous real bezel is still present beyond the proposed edge.
            double[] pts = q.p.clone();
            for (int j = side; j <= side + 1; j++) {
              int k = (j & 3) * 2;
              if (side % 2 == 0) pts[k + 1] += side == 0 ? 17. / 639 : -17. / 639;
              else pts[k] += side == 3 ? 17. / 479 : -17. / 479;
            }
            Quad inset = new Quad(pts);
            if (settle(gate, gate.read(frame, inset)) == TurnGate.BLOCKED) insetBlocked++;
            Imgproc.line(frame, out[side], center, new Scalar(158), 50);
            TurnGate.Sample obstruction = gate.read(frame, q);
            CopyTest.check(
                gate.update(obstruction, q, 11000, false, 500) != TurnGate.BLOCKED,
                "one-frame flash");
            CopyTest.check(
                settle(gate, obstruction) == TurnGate.BLOCKED, "external occlusion missed " + side);
            int newShots = 0;
            for (int k = 0; k < 22; k++) {
              if (gate.update(content, q, 11200 + 110 * k, false, 500) == TurnGate.READY) {
                gate.last = content;
                gate.reset();
                newShots++;
              }
            }
            CopyTest.check(newShots == 1, "failed to resume once after obstruction");
            gate.checkOcclusion = false;
            CopyTest.check(
                gate.update(obstruction, q, 11000, false, 500) != TurnGate.BLOCKED,
                "one-frame flash");
            CopyTest.check(settle(gate, obstruction) == TurnGate.READY, "guard switch");
            gate.checkOcclusion = true;
            checked++;
          } finally {
            frame.release();
          }
        }
      Mat empty = Mat.zeros(640, 480, CvType.CV_8UC1);
      try {
        CopyTest.check(
            finder.track(empty, true, Quad.GUIDE, Quad.PHONE) == null, "stale quad on empty frame");
        CopyTest.check(gate.read(empty, Quad.GUIDE).dark(), "fully black frame");
        empty.setTo(new Scalar(16));
        CopyTest.check(gate.read(empty, Quad.GUIDE).dark(), "video black counted as content");
        Imgproc.putText(empty, "08:12", new Point(180, 300), 0, 1.3, new Scalar(205), 3);
        CopyTest.check(!gate.read(empty, Quad.GUIDE).dark(), "sparse black page missed");
      } finally {
        empty.release();
      }
    }
    System.out.println("occlusion insetFalseAlarms=" + insetBlocked);
    CopyTest.check(insetBlocked == 0, "inset frame confused content with a finger");
    System.out.println(
        "occlusion PASS photo=" + checked + " crossing=" + checked + " disabled=" + checked);
  }
}
