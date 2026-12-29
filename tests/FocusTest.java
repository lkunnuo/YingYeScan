package cn.yingye.scan;

import java.io.*;
import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;

final class FocusTest {
  static void run() throws Exception {
    int correct = 0, total = 0, changed = 0;
    try (BufferedReader input = new BufferedReader(new FileReader("series.txt"));
        TurnGate gate = new TurnGate()) {
      String line;
      while ((line = input.readLine()) != null) {
        String[] p = line.split(" ");
        Quad truth = new Quad(Arrays.stream(p, 3, 11).mapToDouble(Double::parseDouble).toArray());
        Mat clear = Imgcodecs.imread(p[0], 0);
        try {
          TurnGate.Sample sample = gate.read(clear, truth);
          if (gate.softRegion(sample) >= 0) changed++;
          total++;
        } finally {
          clear.release();
        }
        if (!"1".equals(p[2])) continue;
        String[] names = {"upper", "lower", "left", "right"};
        double[] center = CameraEngine.aim(truth, .75, -1);
        for (int i = 0; i < 4; i++) {
          int direction = new int[] {0, 2, 3, 5}[i];
          for (boolean blank : new boolean[] {false, true}) {
            String name = "focus-" + p[1] + "-" + names[i] + (blank ? "-blank" : "") + ".png";
            Mat image = Imgcodecs.imread(name, 0);
            try {
              CopyTest.check(!image.empty(), name);
              TurnGate.Sample sample = gate.read(image, truth);
              int region = gate.softRegion(sample);
              if (region != (blank ? -1 : direction)) {
                System.out.println(
                    "focus error " + name + " got=" + region + " " + Arrays.toString(sample.sharp));
                continue;
              }
              double[] target = CameraEngine.aim(truth, .75, region);
              int axis = i < 2 ? 1 : 0;
              double movement = (target[axis] - center[axis]) * (i % 2 == 0 ? -1 : 1);
              if (!blank) CopyTest.check(movement > .025, "wrong focus direction " + name);
              correct++;
            } finally {
              image.release();
            }
          }
        }
      }
    }
    System.out.println(
        "focus regions=" + correct + "/24 clear=" + total + " unnecessary=" + changed);
    CopyTest.check(correct == 24 && total == 90 && changed == 0, "focus targeting");
  }
}
