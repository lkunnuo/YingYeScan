package cn.yingye.scan;

import android.content.*;
import android.graphics.*;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;

final class Widgets {
  static final int MINT = 0xff68f2c5,
      INK = 0xff101619,
      FAINT = 0xffaab7bb,
      WHITE = 0xfff6fafa,
      SOFT = 0xff202a2e,
      PANEL = 0xff192125;

  static int dp(Context c, float v) {
    return Math.round(v * c.getResources().getDisplayMetrics().density);
  }

  static Paint pen(int color, float width) {
    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    p.setColor(color);
    p.setStrokeCap(Paint.Cap.ROUND);
    p.setStrokeJoin(Paint.Join.ROUND);
    if (width > 0) {
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(width);
    }
    return p;
  }

  static class Icon extends View {
    String type;
    int color = WHITE;

    Icon(Context c, String name, String desc) {
      super(c);
      type = name;
      setContentDescription(desc);
      setFocusable(true);
    }

    void tint(int c) {
      color = c;
      invalidate();
    }

    void line(Canvas c, Paint p, float... pts) {
      for (int i = 0; i < pts.length - 3; i += 2)
        c.drawLine(pts[i], pts[i + 1], pts[i + 2], pts[i + 3], p);
    }

    @Override
    protected void onDraw(Canvas c) {
      super.onDraw(c);
      float s = Math.min(getWidth(), getHeight()) / 44f;
      c.translate(getWidth() / 2f, getHeight() / 2f);
      c.scale(s, s);
      Paint p = pen(isPressed() ? MINT : color, 1.8f);
      switch (type) {
        case "folder":
          line(c, p, -10, -6, -10, 7, 10, 7, 10, -5, 0, -5, -3, -8, -10, -8, -10, -6);
          line(c, p, -6, -1, 6, -1);
          break;
        case "settings":
          for (int i = -1; i <= 1; i++) {
            float x = i == 0 ? 4 : -4, y = i * 7;
            line(c, p, -10, y, x - 2.4f, y);
            line(c, p, x + 2.4f, y, 10, y);
            c.drawCircle(x, y, 2.4f, p);
          }
          break;
        case "back":
          line(c, p, 3, -8, -5, 0, 3, 8);
          break;
        case "next":
          line(c, p, -3, -8, 5, 0, -3, 8);
          break;
        case "add":
          line(c, p, -8, 0, 8, 0);
          line(c, p, 0, -8, 0, 8);
          break;
        case "more":
          for (int i = -1; i <= 1; i++) c.drawCircle(i * 6, 0, 1.55f, pen(color, 0));
          break;
        case "pic":
          c.drawRoundRect(-10, -9, 10, 9, 3, 3, p);
          c.drawCircle(-4, -3, 1.55f, p);
          line(c, p, -10, 6, -5, 1, 0, 5, 5, -2, 10, 3);
          break;
        case "done":
          line(c, p, -8, -1, -2, 5, 9, -6);
          break;
        case "edit":
          line(c, p, -8, 8, -7, 3, 5, -9, 9, -5, -3, 7, -8, 8);
          line(c, p, 2, -6, 6, -2);
          break;
        case "frame":
          for (int i = 0; i < 4; i++) {
            line(c, p, -10, -5, -10, -10, -5, -10);
            c.rotate(90);
          }
          c.drawRoundRect(-5, -7, 5, 7, 1.5f, 1.5f, p);
          break;
        case "focus":
          for (int i = 0; i < 4; i++) {
            line(c, p, 0, -11, 0, -7);
            c.rotate(90);
          }
          c.drawCircle(0, 0, 8, p);
          c.drawCircle(0, 0, 2.5f, p);
          break;
        case "shutter":
          c.scale(44f / 84, 44f / 84);
          c.drawCircle(0, 0, 37, pen(color, 2.5f));
          if (color == MINT) {
            c.drawCircle(0, 0, 31, pen(0xff15463c, 0));
            c.drawRoundRect(-11, -11, 11, 11, 4, 4, pen(MINT, 0));
          } else c.drawCircle(0, 0, isPressed() ? 27 : 31.5f, pen(WHITE, 0));
          break;
        case "grid":
          for (int i = 0; i < 4; i++) {
            c.drawRoundRect(-9, -9, -1.8f, -1.8f, 1, 1, p);
            c.rotate(90);
          }
          break;
      }
    }

    @Override
    protected void drawableStateChanged() {
      super.drawableStateChanged();
      invalidate();
    }
  }

  interface FrameFocus {
    void at(float x, float y);
  }

  static final class Frame extends View {
    final float d;
    private final Path path = new Path();
    private final float[] a = new float[8];
    private static final int[] DIRS = {2, 6};
    private final Paint outline, brackets, guides, focus;
    private boolean tapPoint;
    FrameFocus listener;
    Quad q;
    boolean ready, fixed, focusing;
    int drag = -1;
    java.util.function.BooleanSupplier startAdjust;
    java.util.function.Consumer<Quad> adjust;
    float tapX, tapY;
    long tapped = -5000, flash = -5000;

    Frame(Context c) {
      super(c);
      d = getResources().getDisplayMetrics().density;
      setContentDescription("取景区域，点击对焦");
      outline = pen(MINT, 1.05f * d);
      brackets = pen(MINT, 3.1f * d);
      guides = pen(0xb5ffffff, 2 * d);
      focus = pen(0xffffd675, 1.7f * d);
      setClickable(true);
      setFocusable(true);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
      int action = event.getActionMasked();
      if (action == MotionEvent.ACTION_DOWN && fixed && q != null) {
        double near = 30 * d;
        for (int i = 0; i < 4; i++) {
          double dist =
              Math.hypot(event.getX() - q.x(i) * getWidth(), event.getY() - q.y(i) * getHeight());
          if (dist < near) {
            drag = i;
            near = dist;
          }
        }
        if (drag >= 0 && startAdjust != null && !startAdjust.getAsBoolean()) drag = -1;
      }
      if (drag >= 0) {
        if (fixed
            && q != null
            && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
          double[] coords = q.p.clone();
          coords[drag * 2] = ScreenFinder.clamp(event.getX() / getWidth());
          coords[drag * 2 + 1] = ScreenFinder.clamp(event.getY() / getHeight());
          Quad next = new Quad(coords);
          if (next.valid() && next.area() > .035) {
            q = next;
            invalidate();
          }
        }
        if (action == MotionEvent.ACTION_UP && adjust != null && fixed && q != null)
          adjust.accept(q);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) drag = -1;
        return true;
      }
      if (action == MotionEvent.ACTION_UP) {
        tapPoint = true;
        tapX = event.getX();
        tapY = event.getY();
        performClick();
      }
      return true;
    }

    @Override
    public boolean performClick() {
      super.performClick();
      if (!tapPoint) {
        tapX = getWidth() * .5f;
        tapY = getHeight() * .5f;
      }
      tapPoint = false;
      if (listener != null && getWidth() > 0 && getHeight() > 0)
        listener.at(tapX / getWidth(), tapY / getHeight());
      return true;
    }

    void tap(float x, float y) {
      tapX = x;
      tapY = y;
      tapped = SystemClock.uptimeMillis();
      invalidate();
    }

    void flash() {
      flash = SystemClock.uptimeMillis();
      invalidate();
    }

    void outline(Quad value, boolean focused, boolean locked) {
      if (!locked) drag = -1;
      if (q == null && value == null && ready == focused && fixed == locked) return;
      q = value;
      ready = focused;
      fixed = locked;
      invalidate();
    }

    protected void onDraw(Canvas c) {
      float w = getWidth(), h = getHeight();
      if (q != null) {
        int color = fixed || focusing ? 0xff81c6ff : ready ? MINT : 0xffffdb88;
        path.rewind();
        for (int i = 0; i < 4; i++) {
          float x = (float) q.x(i) * w, y = (float) q.y(i) * h;
          a[2 * i] = x;
          a[2 * i + 1] = y;
          if (i == 0) path.moveTo(x, y);
          else path.lineTo(x, y);
        }
        path.close();
        c.save();
        c.clipOutPath(path);
        c.drawColor(0x42000000);
        c.restore();
        outline.setColor(color);
        brackets.setColor(color);
        c.drawPath(path, outline);
        if (fixed) for (int i = 0; i < 8; i += 2) c.drawCircle(a[i], a[i + 1], 6 * d, brackets);
        Paint thick = brackets;
        for (int i = 0; i < 8; i += 2)
          for (int delta : DIRS) {
            int k = (i + delta) % 8;
            float x = a[i], y = a[i + 1], dx = a[k] - x, dy = a[k + 1] - y;
            float v = (float) Math.min(.25, 16 * d / Math.hypot(dx, dy));
            c.drawLine(x, y, x + v * dx, y + v * dy, thick);
          }
      } else {
        Paint p = guides;
        for (int i = 0; i < 4; i++) {
          c.save();
          c.scale(i % 2 == 0 ? 1 : -1, i < 2 ? 1 : -1, w / 2, h / 2);
          c.drawLine(15 * d, 15 * d, 32 * d, 15 * d, p);
          c.drawLine(15 * d, 15 * d, 15 * d, 32 * d, p);
          c.restore();
        }
      }
      long t = SystemClock.uptimeMillis() - tapped;
      if (t < 950) {
        float r = d * (23 + 9 * Math.max(0, 1 - t / 180f));
        c.drawRoundRect(tapX - r, tapY - r, tapX + r, tapY + r, 6 * d, 6 * d, focus);
        postInvalidateOnAnimation();
      }
      long z = SystemClock.uptimeMillis() - flash;
      if (z < 160) {
        c.drawColor(Color.argb((int) (100 * (1 - z / 160f)), 255, 255, 255));
        postInvalidateOnAnimation();
      }
    }
  }

  static class Editor extends View {
    Bitmap bitmap;
    private final Path poly = new Path(), lens = new Path();
    private final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG),
        tint = pen(MINT, 0),
        dark = pen(INK, 0),
        stroke,
        crossHair;
    final RectF box = new RectF();
    final float d;
    Quad q;
    int chosen = -1;
    boolean crop;
    float zoom = 1, tx, ty, px, py;
    final ScaleGestureDetector scale;
    final GestureDetector gesture;

    Editor(Context c, Quad points, boolean editing) {
      super(c);
      d = getResources().getDisplayMetrics().density;
      q = points;
      stroke = pen(MINT, 2 * d);
      crossHair = pen(MINT, 1.6f * d);
      crop = editing;
      setContentDescription(crop ? "拖动四个角调整选区" : "双击或双指缩放查看细节");
      scale =
          new ScaleGestureDetector(
              c,
              new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                public boolean onScale(ScaleGestureDetector det) {
                  zoomAt(zoom * det.getScaleFactor(), det.getFocusX(), det.getFocusY());
                  return true;
                }
              });
      gesture =
          new GestureDetector(
              c,
              new GestureDetector.SimpleOnGestureListener() {
                public boolean onDown(MotionEvent e) {
                  return true;
                }

                public boolean onDoubleTap(MotionEvent e) {
                  zoomAt(zoom > 1.05 ? 1 : 2.7f, e.getX(), e.getY());
                  return true;
                }
              });
    }

    void zoomAt(float z, float x, float y) {
      z = Math.max(1, Math.min(6, z));
      float r = z / zoom;
      tx += (x - getWidth() / 2f - tx) * (1 - r);
      ty += (y - getHeight() / 2f - ty) * (1 - r);
      zoom = z;
      clamp();
      invalidate();
    }

    void clamp() {
      float dx = Math.max(0, (box.width() * zoom - getWidth()) * .5f),
          dy = Math.max(0, (box.height() * zoom - getHeight()) * .5f);
      tx = Math.min(dx, Math.max(-dx, tx));
      ty = Math.min(dy, Math.max(-dy, ty));
    }

    void bitmap(Bitmap b) {
      bitmap = b;
      invalidate();
    }

    float x(int i) {
      return box.left + (float) q.x(i) * box.width();
    }

    float y(int i) {
      return box.top + (float) q.y(i) * box.height();
    }

    protected void onDraw(Canvas c) {
      if (bitmap == null || bitmap.isRecycled()) return;
      int w = getWidth(), h = getHeight();
      float inset = crop ? 20 * d : 2 * d;
      float f = Math.min((w - 2 * inset) / bitmap.getWidth(), (h - 2 * inset) / bitmap.getHeight());
      float a = bitmap.getWidth() * f / 2, b = bitmap.getHeight() * f / 2;
      box.set(w * .5f - a, h * .5f - b, w * .5f + a, h * .5f + b);

      c.save();
      c.translate(tx, ty);
      c.scale(zoom, zoom, w * .5f, h * .5f);
      c.drawBitmap(bitmap, null, box, filter);
      c.restore();
      if (!crop) return;
      poly.rewind();
      poly.moveTo(x(0), y(0));
      for (int i = 1; i < 4; i++) poly.lineTo(x(i), y(i));
      poly.close();
      c.save();
      c.clipOutPath(poly);
      c.drawColor(0x88000000);
      c.restore();
      c.drawPath(poly, stroke);
      for (int i = 0; i < 4; i++) {
        c.drawCircle(x(i), y(i), 8 * d, dark);
        c.drawCircle(x(i), y(i), 7 * d, stroke);
        c.drawCircle(x(i), y(i), 3 * d, tint);
      }
      if (chosen >= 0) {
        float r = 45 * d,
            u = x(chosen),
            v = y(chosen),
            mx = u > w * .5f ? 55 * d : w - 55 * d,
            my = 56 * d;
        lens.rewind();
        lens.addCircle(mx, my, r, Path.Direction.CW);
        c.save();
        c.clipPath(lens);
        c.drawColor(INK);
        c.translate(mx - u, my - v);
        c.scale(2.8f, 2.8f, u, v);
        c.drawBitmap(bitmap, null, box, filter);
        c.restore();
        Paint p = crossHair;
        c.drawPath(lens, p);
        c.drawLine(mx - 10 * d, my, mx + 10 * d, my, p);
        c.drawLine(mx, my - 10 * d, mx, my + 10 * d, p);
      }
    }

    @Override
    public boolean performClick() {
      super.performClick();
      if (!crop) zoomAt(zoom > 1.05f ? 1 : 2.7f, getWidth() * .5f, getHeight() * .5f);
      return true;
    }

    public boolean onTouchEvent(MotionEvent e) {
      int action = e.getActionMasked();
      float u = e.getX(), v = e.getY();
      if (!crop) {
        gesture.onTouchEvent(e);
        scale.onTouchEvent(e);
        if (action == MotionEvent.ACTION_MOVE
            && e.getPointerCount() == 1
            && !scale.isInProgress()) {
          tx += u - px;
          ty += v - py;
          clamp();
          invalidate();
        }
        px = u;
        py = v;
        return true;
      }
      if (action == 0) {
        double best = 54 * d;
        chosen = -1;
        for (int i = 0; i < 4; i++) {
          double r = Math.hypot(u - x(i), v - y(i));
          if (r < best) {
            chosen = i;
            best = r;
          }
        }
      }
      if (action == 2 && chosen >= 0 && box.width() > 0) {
        double[] v2 = q.p.clone();
        v2[chosen * 2] = ScreenFinder.clamp((u - box.left) / box.width());
        v2[chosen * 2 + 1] = ScreenFinder.clamp((v - box.top) / box.height());
        Quad next = new Quad(v2);
        if (next.valid()) q = next;
      }
      if (action == 1 || action == 3) chosen = -1;
      invalidate();
      return true;
    }
  }
}
