package cn.yingye.scan;

import java.io.*;
import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;

public final class Motion {
  static void run() throws Exception {
    for (String name :
        new String[] {"steady", "angle", "dark", "shake", "similar", "obstacle", "bands", "mix"}) {
      StringBuilder shots = new StringBuilder(), order = new StringBuilder();
      try (ScreenFinder f = new ScreenFinder();
          TurnGate g = new TurnGate();
          BufferedReader frames = new BufferedReader(new FileReader(name + ".txt"))) {
        int seen = 0, total = 0;
        String line;
        long last = -1000;
        TurnGate.Sample prev = null;
        Quad shown = null;
        while ((line = frames.readLine()) != null) {
          String[] p = line.split(" ");
          long now = 10000 + (total++) * 100L;
          Mat frame = Imgcodecs.imread(p[0] + ".jpg", 0);
          Quad q = f.track(frame, true, shown, Quad.PHONE);
          if (!f.complete(q)) {
            g.missed(frame, now);
            frame.release();
            shown = null;
            continue;
          }
          seen++;
          if (q.diff(shown) < .024) q = shown.blend(q, q.diff(shown) < .006 ? .19 : .63);
          TurnGate.Sample s = g.read(frame, q);
          int state = g.update(s, q, now, false, 500);
          System.out.printf(
              Locale.US,
              "sample %s %s %s %.2f %.2f %.2f %.2f %.3f %d %d %d %.3f %.3f%n",
              p[0],
              p[1],
              p[2],
              s.avg,
              s.focus(),
              s.delta(prev),
              s.delta(g.last),
              q.diff(shown),
              state,
              s.gap,
              s.missing,
              s.offset(g.last),
              s.localChange(g.last));
          if (state == TurnGate.READY && now - last >= 820) {
            order.append(p[1]);
            if (!p[2].equals("still") && !p[2].equals("band"))
              throw new AssertionError("obstructed transition " + p[0]);
            shots.append(p[1] + ":" + p[2] + "@" + (total - 1) + " ");
            g.last = s;
            g.reset();
            last = now;
          }
          prev = s;
          shown = q;
          frame.release();
        }
        System.out.println("sequence " + name + " " + seen + "/" + total + " " + shots);
        String expected =
            switch (name) {
              case "shake" -> "1";
              case "similar" -> "45";
              case "obstacle" -> "123";
              case "bands" -> "12";
              default -> "1234";
            };
        if (!expected.equals(order.toString()))
          throw new AssertionError(name + " " + order + " vs " + expected);
      }
    }
  }
}
