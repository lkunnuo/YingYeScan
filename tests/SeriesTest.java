package cn.yingye.scan;

import java.io.*;
import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;

/** Track each ID, not just the total number of shutter events. */
final class SeriesTest {
  static void run() throws Exception {
    int bad = 0, total = 0, wrong = 0, shots = 0, missed = 0, duplicates = 0;
    try (BufferedReader input = new BufferedReader(new FileReader("series.txt"))) {
      for (int angle : new int[] {0, 25, 40}) {
        List<Integer> order = new ArrayList<>();
        try (ScreenFinder f = new ScreenFinder();
            TurnGate gate = new TurnGate()) {
          Quad prior = null;
          long now = 10000, lastShot = 0;
          for (int page = 1; page <= 30; page++) {
            String[] p = input.readLine().split(" ");
            CopyTest.check(
                Integer.parseInt(p[1]) == angle && Integer.parseInt(p[2]) == page, "series order");
            Quad truth =
                new Quad(Arrays.stream(p, 3, 11).mapToDouble(Double::parseDouble).toArray());
            Mat img = Imgcodecs.imread(p[0], 0);
            int captured = 0, state = -1;
            double diff = 0, local = 0;
            try {
              CopyTest.check(!img.empty(), p[0]);
              // A long pause also checks that a stationary page doesn't fire again.
              for (int k = 0; k < (page % 6 == 0 ? 42 : 19); k++) {
                now += 110;
                Quad q = f.track(img, true, prior, Formats.AIR);
                if (!f.complete(q)) {
                  gate.missed(img, now);
                  prior = null;
                  state = -1;
                  continue;
                }
                if (q.diff(prior) < .024) q = prior.blend(q, q.diff(prior) < .006 ? .19 : .63);
                prior = q;
                TurnGate.Sample s = gate.read(img, q);
                state = gate.update(s, q, now, false, 500);
                diff = s.delta(gate.last);
                local = s.localChange(gate.last);
                if (state == TurnGate.READY && !s.dark() && now - lastShot >= 820) {
                  if (truth.diff(q) >= .05) wrong++;
                  captured++;
                  shots++;
                  order.add(page);
                  lastShot = now;
                  gate.last = s;
                  gate.reset();
                }
              }
            } finally {
              img.release();
            }
            if (captured != 1) {
              bad++;
              if (captured == 0) missed++;
              else duplicates += captured - 1;
              System.out.printf(
                  Locale.US,
                  "series error %s shots=%d state=%d diff=%.1f local=%.2f shape=%.3f%n",
                  p[0],
                  captured,
                  state,
                  diff,
                  local,
                  truth.diff(prior));
            }
            total++;
          }
        }
        System.out.println("series angle=" + angle + " order=" + order);
      }
    }
    System.out.println(
        "series pages="
            + total
            + " shots="
            + shots
            + " missed="
            + missed
            + " duplicates="
            + duplicates
            + " wrongCrop="
            + wrong);
    CopyTest.check(total == 90 && bad == 0 && wrong == 0, "numbered pages");
  }
}
