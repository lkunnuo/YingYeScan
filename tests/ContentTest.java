package cn.yingye.scan;

import java.io.*;
import java.util.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

/** Arrow-straight columns can be picked as a bezel even if every corner is within 5%. */
final class ContentTest {
  // Keep a margin for text on the left and right, the first line and the bottom gesture.
  // The points correspond to the 405 x 880 source canvas in night.py, excluding rounded corners.
  private static Quad[] marks(Quad truth) {
    MatOfPoint2f source = new MatOfPoint2f(Quad.FULL.points(404, 879, 0));
    MatOfPoint2f target = new MatOfPoint2f(truth.points(1, 1, 0));
    MatOfPoint2f points =
        new MatOfPoint2f(
            new Point(55, 15),
            new Point(349, 15),
            new Point(268, 871),
            new Point(134, 871),
            new Point(21, 36),
            new Point(383, 50),
            new Point(383, 830),
            new Point(21, 819));
    Mat transform = Imgproc.getPerspectiveTransform(source, target);
    try {
      Core.perspectiveTransform(points, points, transform);
      Point[] p = points.toArray();
      Quad[] result = new Quad[2];
      for (int i = 0; i < 2; i++) {
        double[] xy = new double[8];
        for (int j = 0; j < 4; j++) {
          xy[2 * j] = p[i * 4 + j].x;
          xy[2 * j + 1] = p[i * 4 + j].y;
        }
        result[i] = new Quad(xy);
      }
      return result;
    } finally {
      source.release();
      target.release();
      points.release();
      transform.release();
    }
  }

  static void run() throws Exception {
    int n = 0, missing = 0, outside = 0, cropped = 0;
    Mat scaled = new Mat(), luma = new Mat();
    try (ScreenFinder finder = new ScreenFinder();
        BufferedReader rows = new BufferedReader(new FileReader("night.txt"))) {
      String line;
      while ((line = rows.readLine()) != null) {
        String[] fields = line.split(" ");
        Quad truth =
            new Quad(Arrays.stream(fields, 2, 10).mapToDouble(Double::parseDouble).toArray());
        Quad[] bounds = marks(truth);
        Mat image = Imgcodecs.imread(fields[0], Imgcodecs.IMREAD_GRAYSCALE);
        try {
          CopyTest.check(!image.empty(), fields[0]);
          for (int h : new int[] {640, 920}) {
            Imgproc.resize(image, scaled, new Size(h * 3 / 4, h));
            for (boolean limited : new boolean[] {false, true}) {
              // Approximate a video-range camera's luma floor independently of its codec.
              scaled.convertTo(luma, CvType.CV_8U, limited ? .856 : 1, limited ? 16 : 0);
              for (boolean phone : new boolean[] {false, true}) {
                n++;
                Quad q = finder.find(luma, phone, null, phone ? Formats.AIR : Formats.SMART);
                if (!finder.complete(q)) missing++;
                else {
                  boolean wrong = truth.diff(q) >= .05;
                  boolean clipped = !q.encloses(bounds[0], 0) || !q.encloses(bounds[1], 0);
                  if (wrong) outside++;
                  if (clipped) cropped++;
                  if (!wrong && !clipped) continue;
                }
                System.out.printf(
                    Locale.US,
                    "content failure %s h=%d limited=%b phone=%b %s%n",
                    fields[0],
                    h,
                    limited,
                    phone,
                    q);
              }
            }
          }
        } finally {
          image.release();
        }
      }
    } finally {
      scaled.release();
      luma.release();
    }
    System.out.printf(
        Locale.US,
        "content tested=%d noFrame=%d outside5%%=%d clipped=%d%n",
        n,
        missing,
        outside,
        cropped);
    CopyTest.check(n >= 640 && missing + outside + cropped == 0, "screen content regression");
  }
}
