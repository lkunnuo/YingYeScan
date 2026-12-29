package cn.yingye.scan;

import java.util.Locale;

final class Formats {
  // Pending auto-crops can defer aspect selection until the full photo is decoded.
  static final double SMART = 0;
  static final double AIR = 1260. / 2736;
  static final String[] TITLES = {
    "iPhone 17 Pro Max",
    "iPhone Air",
    "19.5 ∶ 9",
    "20 ∶ 9",
    "18 ∶ 9",
    "16 ∶ 9",
    "16 ∶ 10",
    "4 ∶ 3",
    "自定义屏幕",
    "纸张 / 自由比例"
  };
  static final String[] NOTES = {
    "1320 × 2868",
    "1260 × 2736",
    "例如 1080 × 2340",
    "例如 1080 × 2400",
    "例如 1080 × 2160",
    "例如 1080 × 1920",
    "例如 1600 × 2560",
    "例如 1536 × 2048",
    "输入被拍设备的屏幕分辨率",
    "按四条边估算，适合纸张和任意区域"
  };
  static final double[] RATIOS = {
    Quad.PHONE, AIR, 9. / 19.5, 9. / 20, 9. / 18, 9. / 16, 10. / 16, 3. / 4
  };

  // Only snap common, tall displays. Free-form documents should retain
  // their measured shape, particularly near A4 and tablet proportions.
  static double infer(Quad q, double width, double height) {
    if (q == null) return 0;
    double aspect = q.planeAspect(width, height);
    double shape = Math.min(aspect, 1 / aspect);
    if (shape < .355 || shape > .59) return 0;
    double pick = Quad.PHONE;
    for (double r : new double[] {.45, .5, .5625})
      if (Math.abs(shape - r) + .012 < Math.abs(shape - pick)) pick = r;
    return pick;
  }

  static double validate(double ratio) {
    return ratio >= .25 && ratio <= 1 ? ratio : Quad.PHONE;
  }

  static double custom(int a, int b) {
    if (a < 1 || b < 1 || a > 65535 || b > 65535 || Math.min(a, b) * 4 < Math.max(a, b))
      throw new IllegalArgumentException();
    return Math.min(a, b) / (double) Math.max(a, b);
  }

  static int index(boolean phone, double ratio) {
    if (!phone) return RATIOS.length + 1;
    for (int i = 0; i < RATIOS.length; i++) if (Math.abs(RATIOS[i] - ratio) < .00001) return i;
    return RATIOS.length;
  }

  static String label(boolean phone, double ratio, boolean shortForm) {
    int i = index(phone, ratio);
    if (i == RATIOS.length + 1) return shortForm ? "自由比例" : TITLES[i];
    if (i == 1 && shortForm) return "iPhone Air";
    if (i == 0 && shortForm) return "17 Pro Max";
    if (i == RATIOS.length)
      return String.format(Locale.CHINA, shortForm ? "%.3f ∶ 1" : "自定义 · %.3f ∶ 1", ratio);
    return TITLES[i];
  }
}
