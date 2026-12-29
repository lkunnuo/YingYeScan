package cn.yingye.scan;

import java.util.Locale;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

/** Simulate changing pages without moving the phone, including a single column of new numbers. */
final class ThemeTest {
  static void run() {
    int once = 0, missed = 0, duplicates = 0;
    for (int i = 0; i < 20; i++) {
      try (ScreenFinder f = new ScreenFinder();
          TurnGate gate = new TurnGate()) {
        Quad q = null;
        long now = 10000, lastShot = 0;
        for (String kind : new String[] {"white", "black", "low", "gradient"}) {
          String name = String.format(Locale.US, "night-%02d-%s.jpg", i, kind);
          Mat img = Imgcodecs.imread(name, Imgcodecs.IMREAD_GRAYSCALE);
          int shots = 0;
          try {
            CopyTest.check(!img.empty(), name);
            for (int k = 0; k < 22; k++) {
              now += 110;
              Quad result = f.track(img, false, q, Formats.SMART);
              if (!f.complete(result)) {
                gate.missed(img, now);
                q = null;
                continue;
              }
              if (result.diff(q) < .024)
                result = q.blend(result, result.diff(q) < .006 ? .19 : .63);
              q = result;
              TurnGate.Sample sample = gate.read(img, q);
              int state = gate.update(sample, q, now, false, 500);
              if (state == TurnGate.READY && !sample.dark() && now - lastShot >= 820) {
                shots++;
                lastShot = now;
                gate.last = sample;
                gate.reset();
              }
            }
          } finally {
            img.release();
          }
          if (shots == 1) once++;
          else {
            if (shots == 0) missed++;
            else duplicates += shots - 1;
            System.out.println(name + " shots=" + shots);
          }
        }
      }
    }
    System.out.println("themes once=" + once + " missed=" + missed + " duplicates=" + duplicates);
    CopyTest.check(once >= 76 && duplicates == 0, "theme changes");
  }
}
