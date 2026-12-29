package cn.yingye.scan;

import java.util.Arrays;

/**
 * A light display can be the only readable object, well off the optical axis, or extend right
 * through the top and bottom of the photo. Fit its boundary independently of the preview. An open
 * contour is never a complete page.
 */
final class ScreenSurface {
  static final class Match {
    final Quad q;
    final boolean near, partial;

    Match(Quad q, boolean near, boolean partial) {
      this.q = q;
      this.near = near;
      this.partial = partial;
    }
  }

  private static final int N = 43, ENDS = 83;
  private int w, h, step, nx, ny, cut;
  private byte[] y;
  private int[] label = new int[0], queue = new int[0], left = new int[0], right = new int[0];
  private final int[] histogram = new int[256];
  private final double[] u = new double[ENDS], v = new double[ENDS];
  private int lo, hi, centerCount;

  private int pixel(int x, int row) {
    return y[Math.max(0, Math.min(h - 1, row)) * w + Math.max(0, Math.min(w - 1, x))] & 255;
  }

  private static final class Line {
    final double a, b;
    final int count;

    Line(double a, double b, int count) {
      this.a = a;
      this.b = b;
      this.count = count;
    }

    double at(double i) {
      return a + b * i;
    }
  }

  // Coordinates of points unsupported by a dark-to-light transition are omitted.
  // In particular a row of text, rounded corner or touching finger gets no vote.
  private Line fit(int n, double slopeLimit, int min, int exterior) {
    if (n < min) return null;
    double tolerance = Math.max(1.6, Math.min(w, h) * .0047);
    double best = 0, a = 0, b = 0;
    for (int i = 0; i < n; i += 2)
      for (int j = n - 1; j > i; j -= 2) {
        if (Math.abs(u[j] - u[i]) < Math.min(w, h) * .055) continue;
        double s = (v[j] - v[i]) / (u[j] - u[i]);
        if (Math.abs(s) > slopeLimit) continue;
        double start = v[i] - s * u[i], score = 0;
        for (int k = 0; k < n; k++) {
          double offset = v[k] - start - s * u[k];
          double err = Math.abs(offset);
          if (exterior * offset > 2 * tolerance) score -= 1.3;
          if (err < tolerance) score += 1 - .55 * err / tolerance;
        }
        if (score > best) {
          best = score;
          a = start;
          b = s;
        }
      }
    if (best < min * .65) return null;
    int total = 0;
    for (int r = 0; r < 2; r++) {
      double x = 0, y = 0, xx = 0, xy = 0;
      total = 0;
      for (int i = 0; i < n; i++)
        if (Math.abs(v[i] - a - b * u[i]) <= tolerance) {
          x += u[i];
          y += v[i];
          xx += u[i] * u[i];
          xy += u[i] * v[i];
          total++;
        }
      double det = total * xx - x * x;
      if (total < min || det < 1) return null;
      b = (total * xy - x * y) / det;
      a = (y - b * x) / total;
    }
    return Math.abs(b) <= slopeLimit ? new Line(a, b, total) : null;
  }

  // Subsample before labeling. At most ~50k cells, reused between camera callbacks.
  private int component() {
    step = Math.max(2, (Math.max(w, h) + 229) / 230);
    nx = (w - 1) / step + 1;
    ny = (h - 1) / step + 1;
    int size = nx * ny;
    if (label.length < size) {
      label = new int[size];
      queue = new int[size];
    }
    if (left.length < ny) {
      left = new int[ny];
      right = new int[ny];
    }
    int count = 0;
    for (int j = 0, p = 0; j < ny; j++) {
      int idx = j * step * w;
      for (int i = 0; i < nx; i++, p++, idx += step) {
        int z = (y[idx] & 255) >= cut ? -1 : 0;
        label[p] = z;
        count -= z;
      }
    }
    if (count < size * .095 || count > size * .994) return 0;
    int winner = 0, best = 0, seq = 0;
    for (int p = 0; p < size; p++) {
      if (label[p] != -1) continue;
      label[p] = ++seq;
      int tail = 1;
      queue[0] = p;
      for (int head = 0; head < tail; head++) {
        int t = queue[head], x = t % nx;
        if (x > 0 && label[t - 1] == -1) {
          queue[tail++] = t - 1;
          label[t - 1] = seq;
        }
        if (x < nx - 1 && label[t + 1] == -1) {
          queue[tail++] = t + 1;
          label[t + 1] = seq;
        }
        if (t >= nx && label[t - nx] == -1) {
          queue[tail++] = t - nx;
          label[t - nx] = seq;
        }
        if (t + nx < size && label[t + nx] == -1) {
          queue[tail++] = t + nx;
          label[t + nx] = seq;
        }
      }
      if (tail > best) {
        best = tail;
        winner = seq;
      }
    }
    if (best < size * .088) return 0;
    lo = ny;
    hi = 0;
    centerCount = 0;
    for (int j = ny / 4; j < ny * 3 / 4; j++)
      for (int i = nx / 4; i < nx * 3 / 4; i++) if (label[j * nx + i] == winner) centerCount++;
    for (int j = 0; j < ny; j++) {
      int a = 0, b = nx - 1;
      while (a < nx && label[j * nx + a] != winner) a++;
      while (b >= a && label[j * nx + b] != winner) b--;
      left[j] = a * step;
      right[j] = b * step;
      if (b - a > nx * .095) {
        lo = Math.min(lo, j);
        hi = j;
      }
    }
    return best;
  }

  // Find the first strong, signed boundary within one grid interval of an extremum.
  private double crossing(int x, int row, int dx, int dy) {
    int r = Math.max(2, step);
    int mag = 0, at = 0;
    for (int s = -step * 2; s <= step; s++) {
      int xx = x + s * dx, yy = row + s * dy;
      if (xx < r * Math.abs(dx)
          || xx >= w - r * Math.abs(dx)
          || yy < r * Math.abs(dy)
          || yy >= h - r * Math.abs(dy)) continue;
      int out = pixel(xx - r * dx, yy - r * dy), in = pixel(xx + r * dx, yy + r * dy);
      if (out > cut - 15 || in < cut - 5 || in - out <= mag) continue;
      mag = in - out;
      at = s;
    }
    if (mag < 42) return Double.NaN;
    for (int i = at - r; i < at + r; i++) {
      int a = pixel(x + i * dx, row + i * dy), b = pixel(x + (i + 1) * dx, row + (i + 1) * dy);
      if (a < cut && b >= cut) return i + (cut - a) / (double) (b - a);
    }
    return at;
  }

  private Line side(boolean first) {
    int n = 0, sign = first ? 1 : -1;
    for (int j = 0; j < N; j++) {
      int k = lo + (int) Math.round((hi - lo) * (.09 + .82 * j / (N - 1)));
      if (right[k] - left[k] < .12 * w) continue;
      int x = first ? left[k] : right[k], row = k * step;
      double offset = crossing(x, row, sign, 0);
      if (!Double.isFinite(offset)) continue;
      u[n] = row;
      v[n++] = x + sign * offset;
    }
    return fit(n, .51, 12, 0);
  }

  private Line cap(Line l, Line r, boolean first, boolean clipped) {
    int n = 0, sign = first ? 1 : -1;
    int samples = clipped ? ENDS : N;
    for (int j = 0; j < samples; j++) {
      double t = .068 + .864 * j / (samples - 1);
      for (int k = first ? lo : hi; first ? k <= hi : k >= lo; k += sign) {
        int row = k * step;
        double a = l.at(row), b = r.at(row);
        int x = (int) Math.round(a + (b - a) * t);
        if (x < left[k] - step / 2 || x > right[k] + step / 2 || pixel(x, row) < cut - 4) continue;
        double off = crossing(x, row, 0, sign);
        if (Double.isFinite(off)) {
          u[n] = x;
          v[n++] = row + off * sign;
        }
        break;
      }
    }
    return fit(n, 1.05, 9, -sign);
  }

  private boolean clipped(int index) {
    int n = 0;
    for (int j = lo; j <= hi; j++)
      if (right[j] - left[j] > .15 * w && (index == 0 ? left[j] <= step : right[j] >= w - 2 * step))
        n++;
    return n > (hi - lo) * .20;
  }

  private boolean toEdge(boolean first) {
    for (int j = 0; j <= 2; j++) {
      int k = first ? j : ny - 1 - j;
      if (right[k] - left[k] > .17 * w) return true;
    }
    return false;
  }

  private boolean hasOuterRim(Quad q, int side) {
    double x = q.x(side) * (w - 1), row = q.y(side) * (h - 1);
    double dx = q.x(side + 1) * (w - 1) - x, dy = q.y(side + 1) * (h - 1) - row;
    double len = Math.hypot(dx, dy), sx = dy / len, sy = -dx / len;
    int run = 0;
    for (int j = 0; j < 9; j++) {
      double t = .18 + .08 * j, c = x + t * dx, d = row + t * dy;
      if (pixel((int) (c + sx * len * .035), (int) (d + sy * len * .035)) < 48
          && pixel((int) (c + sx * len * .14), (int) (d + sy * len * .14)) < 48) run++;
    }
    if (run < 8) return false;
    // Require a parallel contour outside the band, not a black tabletop.
    for (double step = .16 * len; step < .6 * len; step += 3) {
      int matched = 0;
      for (int j = 0; j < 9; j++) {
        double t = .18 + .08 * j, c = x + t * dx, d = row + t * dy;
        int before = pixel((int) (c + sx * (step - 3)), (int) (d + sy * (step - 3)));
        int after = pixel((int) (c + sx * (step + 3)), (int) (d + sy * (step + 3)));
        if (before < 60 && after - before > 22) matched++;
      }
      if (matched >= 7) return true;
    }
    return false;
  }

  private double middleX(Line l, Line r, double row) {
    return (l.at(row) + r.at(row)) * .5;
  }

  Match find(byte[] data, int width, int height, double ratio) {
    if (width < 125 || height < 180 || height < width * .92 || data.length < width * height)
      return null;
    w = width;
    h = height;
    y = data;
    Arrays.fill(histogram, 0);
    int samples = 0;
    for (int j = 0; j < h; j += Math.max(h / 65, 1))
      for (int i = 0; i < w; i += Math.max(w / 65, 1)) {
        histogram[y[j * w + i] & 255]++;
        samples++;
      }
    int bright = 255, sum = 0;
    while (bright > 0 && (sum += histogram[bright]) < samples * .08) bright--;
    if (bright < 122) return null;
    cut = Math.max(85, Math.min(177, (int) (bright * .69)));
    int count = component();
    if (count == 0 || (hi - lo) * step < .46 * h) return null;
    boolean t = toEdge(true), b = toEdge(false);
    boolean near =
        (t || lo < .12 * ny) && (b || hi > .88 * ny) && (t || b) && count > .42 * nx * ny;
    // A bright background surrounding a dark device is not a close-up.
    if (near && centerCount < nx * ny * .125) return null;
    if (near) {
      t = true;
      b = true;
    }
    boolean cl = clipped(0), cr = clipped(1);
    Line l = side(true), r = side(false);
    if (l == null && !cl || r == null && !cr || l == null && r == null)
      return near && count > .76 * nx * ny ? new Match(Quad.FULL, true, true) : null;
    if (l == null) l = new Line(0, 0, 0);
    if (r == null) r = new Line(w - 1, 0, 0);
    if (Math.max(l.count, r.count) < 23 || Math.abs(l.b - r.b) > .31)
      return near && count > .76 * nx * ny ? new Match(Quad.FULL, true, true) : null;
    double middle = (lo + hi) * step * .5;
    double span = r.at(middle) - l.at(middle);
    if (span < .147 * w || near && span < .53 * w) return null;
    Line top = near ? null : cap(l, r, true, t), bottom = near ? null : cap(l, r, false, b);
    if (t && top != null && (top.count < 9 || top.at(middleX(l, r, lo * step)) > .08 * h))
      top = null;
    if (b && bottom != null && (bottom.count < 9 || bottom.at(middleX(l, r, hi * step)) < .92 * h))
      bottom = null;
    if (!t && top == null || !b && bottom == null) return null;
    if (top == null) top = new Line(0, 0, 0);
    if (bottom == null) bottom = new Line(h - 1, 0, 0);
    if (!near && Math.max(top.count, bottom.count) < 17) return null;
    double[] p = new double[8];
    boolean part = cl || cr || t || b;
    double padding = Math.max(1.9, Math.min(4.3, span * .009));
    // Clamping a single endpoint would tilt a tangent *through* the
    // surviving text. Leave that side open instead.
    if (near)
      for (int j = 0; j < 2; j++) {
        Line cap = j == 0 ? top : bottom;
        double lx = (l.a + l.b * cap.a) / (1 - l.b * cap.b);
        double rx = (r.a + r.b * cap.a) / (1 - r.b * cap.b);
        if (lx < -padding) {
          l = new Line(0, 0, 0);
          part = true;
        }
        if (rx > w - 1 + padding) {
          r = new Line(w - 1, 0, 0);
          part = true;
        }
      }
    if (l.count == 0 && r.count == 0 && near) return new Match(Quad.FULL, true, true);
    double[] projected = new double[8];

    for (int j = 0; j < 4; j++) {
      boolean onLeft = j == 0 || j == 3, onTop = j < 2;
      Line side = onLeft ? l : r, end = onTop ? top : bottom;
      double a = side.a + (onLeft ? -padding : padding);
      double c = end.a + (onTop ? -padding : padding);
      double x = (a + side.b * c) / (1 - side.b * end.b), yy = c + end.b * x;
      if (x < -w * .118 || x > w * 1.118 || yy < -h * .118 || yy > h * 1.118) return null;
      if (x < -padding * 1.5
          || x > w - 1 + padding * 1.5
          || yy < -padding * 1.5
          || yy > h - 1 + padding * 1.5) part = true;
      projected[2 * j] = x / (w - 1);
      projected[2 * j + 1] = yy / (h - 1);
      p[2 * j] = Math.min(1, Math.max(0, x / (w - 1)));
      p[2 * j + 1] = Math.min(1, Math.max(0, yy / (h - 1)));
    }
    Quad q = new Quad(p);
    if (!q.valid() || q.area() < .095) return null;
    if (part && !near) q = q.projected(projected);
    double fill = count / (double) (nx * ny) / q.area();
    if (fill < .62 || fill > 1.044) return null;
    if (!near) {
      double shape = (q.projection == null ? q : q.projection).planeAspect(w, h);
      double wanted = ratio == Formats.SMART ? Quad.PHONE : ratio;
      if (shape < .27 || shape > .615 || Math.abs(Math.log(shape / wanted)) > .38) return null;
      // The component can be an inner white panel on a dark screen. When a
      // dark border extends well beyond both ends, let the full detector
      // compare the nested contours and bezel instead of assuming the panel.
      if (!part && q.area() < .45 && hasOuterRim(q, 0) && hasOuterRim(q, 2)) return null;
    }
    return new Match(q, near, part);
  }
}
