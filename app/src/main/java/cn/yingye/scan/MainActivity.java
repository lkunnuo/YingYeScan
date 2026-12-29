package cn.yingye.scan;

import static cn.yingye.scan.Widgets.*;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.text.*;
import android.util.*;
import android.view.*;
import android.widget.*;
import cn.yingye.scan.Library.Book;
import cn.yingye.scan.Library.Page;
import cn.yingye.scan.Widgets.Icon;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.*;

public final class MainActivity extends Activity implements CameraEngine.Listener {
  private static final int F = -1,
      W = -2,
      CAMERA = 701,
      SAVE = 702,
      IMPORT = 703,
      IMPORT_FLAT = 704,
      IMPORT_PDF = 705;
  private static final int SCAN = 0, GRID = 1, VIEW = 2, TRIM = 3, BOOKS = 4;
  private static final String TAG = "YingYe";
  private static final String[] SPEEDS = {"快  ·  0.3 秒", "标准  ·  0.5 秒", "稳  ·  0.8 秒"};
  private static final int[] DELAYS = {300, 500, 800};
  private static final int[] SHUTTER = {0, 50, 60, 100, 120, 240};
  private int scene = SCAN, mode, ev, wait, shutter;
  private double targetRatio, previewRatio = .75;
  private boolean smart, checkOcclusion, allowPartial;
  private TextView objectButton;
  private TextView captureHelp;
  private LinearLayout paperSuggestion;
  private boolean suggested, inheritedPaper;
  private int screenFrames;
  private boolean compatibility, lowMemory;
  private String cameraDescription = "自动选择后置主摄";
  private int previewRotation;
  private boolean screen, auto, active, requesting, denied, exporting;
  private int generation, restarts;
  private long nextSpaceCheck;
  private boolean enoughSpace = true;
  private volatile Library library;
  private Book book;
  private SharedPreferences prefs;
  private TextureView texture;
  private Frame overlay;
  private CameraEngine camera;
  private Quad corners;
  private View previewPanel, permissionView;
  private TextView status,
      style,
      autoButton,
      lockButton,
      focusButton,
      count,
      documentTitle,
      gridSub;
  private Icon shutterIcon;
  private ImageView thumbnail;
  private PageGrid adapter;
  private Page current;
  private Editor editor;
  private TextView previewTitle, previewSub;
  private String thumbKey = "", loadedKey = "";
  private AlertDialog waitDialog;

  private boolean pdfA4;
  private ArrayList<PdfStream.Image> exported;
  private Toast message;
  private long statusUntil;
  private final Runnable refresh = () -> runOnUiThread(this::changed);
  private final Handler main = new Handler(Looper.getMainLooper());

  private int d(float v) {
    return dp(this, v);
  }

  private GradientDrawable bg(int c, float radius) {
    GradientDrawable a = new GradientDrawable();
    a.setColor(c);
    a.setCornerRadius(d(radius));
    return a;
  }

  private TextView label(String text, int size, int color, boolean bold) {
    TextView v = new TextView(this);
    v.setText(text);
    v.setTextColor(color);
    v.setTextSize(size);
    v.setGravity(Gravity.CENTER);
    v.setIncludeFontPadding(false);
    v.setSingleLine(true);
    v.setEllipsize(TextUtils.TruncateAt.END);
    if (bold) v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    return v;
  }

  private void click(View v, Runnable act) {
    v.setFocusable(true);
    v.setOnClickListener(
        view -> {
          if (!exporting) act.run();
        });
  }

  private TextView pill(String text, int size, int color, int surface, Runnable act) {
    TextView v = label(text, size, color, true);
    v.setBackground(
        new RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33777777), bg(surface, 30), null));
    v.setPadding(d(9), 0, d(9), 0);
    if (getResources().getConfiguration().fontScale > 1.08f
        || getResources().getConfiguration().screenWidthDp < 350) {
      v.setHorizontallyScrolling(false);
      v.setAutoSizeTextTypeUniformWithConfiguration(10, size, 1, TypedValue.COMPLEX_UNIT_SP);
    }
    click(v, act);
    return v;
  }

  private Icon icon(String id, String desc, Runnable act) {
    Icon v = new Icon(this, id, desc);
    click(v, act);
    return v;
  }

  private LinearLayout layout(boolean vertical) {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
    l.setGravity(Gravity.CENTER);
    return l;
  }

  private void add(LinearLayout l, View v, int width, int height, float weight) {
    l.addView(
        v,
        new LinearLayout.LayoutParams(
            width > 0 ? d(width) : width, height > 0 ? d(height) : height, weight));
  }

  private void gap(LinearLayout l, int w, int h) {
    add(l, new Space(this), w, h, 0);
  }

  private void flex(LinearLayout l) {
    add(l, new Space(this), 0, 0, 1);
  }

  private void place(FrameLayout l, View v, int w, int h, int gravity, int hor, int vert) {
    FrameLayout.LayoutParams lp =
        new FrameLayout.LayoutParams(w > 0 ? d(w) : w, h > 0 ? d(h) : h, gravity);
    lp.setMargins(d(hor), d(vert), d(hor), d(vert));
    l.addView(v, lp);
  }

  private void toast(String s) {
    if (message != null) message.cancel();
    message = Toast.makeText(this, s, Toast.LENGTH_SHORT);
    message.show();
  }

  private void tip(String s) {
    if (scene == SCAN) {
      statusUntil = SystemClock.elapsedRealtime() + 1500;
      status.setText(s);
      status.setTextColor(MINT);
    } else toast(s);
  }

  private void present(LinearLayout root) {
    if (Build.VERSION.SDK_INT >= 35) {
      root.setOnApplyWindowInsetsListener(
          (view, window) -> {
            Insets insets =
                window.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return window;
          });
    }
    setContentView(root);
  }

  private void setScene(int id) {
    if (editor != null) {
      editor.bitmap(null);
      editor = null;
    }
    previewSerial++;
    beforePreview = afterPreview = null;
    scanPreviewKey = "";
    generation++;
    scene = id;
    stopCamera();
    thumbKey = loadedKey = "";
    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  }

  @Override
  public void onCreate(Bundle bundle) {
    super.onCreate(bundle);
    if (bundle != null) pdfA4 = bundle.getBoolean("a4");
    prefs = getSharedPreferences("settings", 0);
    targetRatio = Formats.validate(prefs.getFloat("targetRatio", (float) Quad.PHONE));
    // The Android 8–10 ranchu JPEG provider can disconnect during compression.
    boolean oldVirtual =
        Build.VERSION.SDK_INT <= 29
            && Build.HARDWARE.equals("ranchu")
            && Build.PRODUCT.startsWith("sdk_");
    compatibility = prefs.getBoolean("compat", oldVirtual);
    ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
    lowMemory = am.isLowRamDevice() || am.getMemoryClass() <= 128;
    screen = prefs.getBoolean("phone", true);
    smart = prefs.getBoolean("smart", !prefs.contains("phone"));
    inheritedPaper = !screen && !prefs.contains("smart");
    suggested = prefs.getBoolean("paperSuggestionSeen", false);
    checkOcclusion = prefs.getBoolean("guard", true);
    allowPartial = prefs.getBoolean("partialBurst", false);
    mode = prefs.getInt("style", Vision.HD);
    wait = prefs.getInt("wait", 1);
    ev = prefs.getInt("ev", 0);
    library = Library.get(getFilesDir());
    book = library.current;
    library.changed = refresh;
    library.recover(book);
    if (bundle != null && bundle.getInt("screen") == GRID) grid();
    else scan();
  }

  @Override
  protected void onSaveInstanceState(Bundle state) {
    super.onSaveInstanceState(state);
    state.putInt("screen", scene == SCAN ? SCAN : GRID);
    state.putBoolean("a4", pdfA4);
  }

  @Override
  protected void onResume() {
    super.onResume();
    active = true;
    if (scene == SCAN) startCamera();
    changed();
  }

  @Override
  protected void onPause() {
    active = false;
    stopCamera();
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    if (library != null && library.changed == refresh) library.changed = null;
    generation++;
    previewSerial++;
    if (waitDialog != null) waitDialog.dismiss();
    cancelCopy.set(true);
    releasePdf();
    super.onDestroy();
  }

  private void scan() {
    setScene(SCAN);
    statusUntil = 0;
    auto = false;
    corners = null;
    restarts = 0;
    LinearLayout root = layout(true);
    root.setBackgroundColor(INK);
    LinearLayout header = layout(false);
    header.setPadding(d(9), 0, d(9), 0);
    add(root, header, F, 55, 0);
    add(header, icon("folder", "文档库", this::books), 44, 44, 0);
    documentTitle = label("映页", 19, WHITE, true);
    documentTitle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
    click(documentTitle, this::books);
    add(header, documentTitle, 0, 44, 1);
    objectButton = pill("", 13, MINT, 0xff194039, this::chooseObject);
    add(header, objectButton, W, 33, 0);
    gap(header, 5, 0);
    style = pill("", 13, MINT, SOFT, this::chooseMode);
    add(header, style, W, 33, 0);
    updateStyle();
    gap(header, 5, 0);
    add(header, icon("settings", "拍摄设置", this::settings), 44, 44, 0);
    FrameLayout center = new FrameLayout(this);
    center.setBackgroundColor(0xff090e10);
    add(root, center, F, 0, 1);
    FrameLayout window = new FrameLayout(this);
    previewPanel = window;
    previewRatio = .75;
    previewRotation = getWindowManager().getDefaultDisplay().getRotation() * 90;
    window.setBackground(bg(0xff050909, 16));
    window.setClipToOutline(true);
    place(center, window, F, F, Gravity.CENTER, 0, 0);
    center.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitPreview(r - l, b - t));
    texture = new TextureView(this);
    texture.setSurfaceTextureListener(
        new TextureView.SurfaceTextureListener() {
          public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
            if (texture.getSurfaceTexture() == st) startCamera();
          }

          public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {}

          public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
            if (camera != null && st == texture.getSurfaceTexture()) stopCamera();
            return true;
          }

          public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });
    window.addView(texture);
    overlay = new Frame(this);
    window.addView(overlay);
    overlay.startAdjust =
        () -> {
          if (camera == null || !camera.locked() || camera.shooting()) return false;
          pauseAuto();
          return true;
        };
    overlay.adjust =
        q -> {
          if (camera == null || !camera.locked() || camera.shooting()) return;
          camera.fixed(q);
          corners = q;
          tip("已调整选框，点解框恢复跟踪");
        };
    overlay.listener =
        (x, y) -> {
          if (camera != null && !camera.shooting()) {
            overlay.tap(x * overlay.getWidth(), y * overlay.getHeight());
            camera.touch(x, y);
            tip("已指定对焦位置");
          }
        };
    status = label("正在打开相机", 13, WHITE, true);
    status.setPadding(d(14), 0, d(14), 0);
    status.setBackground(bg(0xc71a2225, 18));
    place(window, status, W, 33, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 4, 14);
    TextView perm =
        pill(
            "允许使用相机",
            15,
            INK,
            MINT,
            () -> {
              if (denied && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                startActivity(
                    new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
              } else {
                denied = false;
                startCamera();
              }
            });
    permissionView = perm;
    perm.setVisibility(View.GONE);
    place(window, perm, W, 46, Gravity.CENTER, 0, 0);
    LinearLayout actions = layout(false);
    actions.setPadding(d(13), 0, d(13), 0);
    add(root, actions, F, 57, 0);
    lockButton = pill("锁框", 13, WHITE, SOFT, this::toggleFrame);
    add(actions, lockButton, 0, 36, 1);
    gap(actions, 7, 0);
    focusButton = pill("锁焦", 13, WHITE, SOFT, this::toggleFocus);
    add(actions, focusButton, 0, 36, 1);
    gap(actions, 7, 0);
    autoButton = pill("自动连拍", 13, MINT, 0xff173e36, this::toggleAuto);
    add(actions, autoButton, 0, 36, 1.45f);
    gap(actions, 5, 0);
    add(actions, icon("pic", "导入图片或 PDF", this::importPhoto), 42, 42, 0);
    FrameLayout bottom = new FrameLayout(this);
    add(root, bottom, F, 94, 0);
    FrameLayout tray = new FrameLayout(this);
    tray.setBackground(bg(SOFT, 13));
    tray.setClipToOutline(true);
    click(tray, this::grid);
    tray.setContentDescription("查看已拍页面");
    place(bottom, tray, 56, 62, Gravity.START | Gravity.CENTER_VERTICAL, 27, 0);
    Icon empty = new Icon(this, "grid", "页面");
    empty.tint(FAINT);
    place(tray, empty, 40, 40, Gravity.CENTER, 0, 0);
    thumbnail = new ImageView(this);
    thumbnail.setScaleType(ImageView.ScaleType.FIT_CENTER);
    tray.addView(thumbnail);
    count = label("", 12, INK, true);
    count.setBackground(bg(MINT, 9));
    count.setPadding(d(6), 0, d(6), 0);
    place(tray, count, W, 19, Gravity.END | Gravity.BOTTOM, 3, 3);
    shutterIcon = icon("shutter", "拍摄一页", this::shoot);
    place(bottom, shutterIcon, 84, 84, Gravity.CENTER, 0, 0);
    TextView done = pill("完成", 15, INK, MINT, this::grid);
    place(bottom, done, 64, 44, Gravity.END | Gravity.CENTER_VERTICAL, 23, 0);
    captureHelp = label("轻点画面对焦   ·   音量键拍摄", 12, FAINT, false);
    add(root, captureHelp, F, 34, 0);
    paperSuggestion = layout(false);
    screenFrames = 0;
    add(
        paperSuggestion,
        pill(
            "拍手机屏幕，点此切到智能识别",
            12,
            MINT,
            0xff194039,
            () -> {
              if (camera != null && camera.shooting()) return;
              pauseAuto();
              changeObject(true, true, targetRatio);
            }),
        0,
        34,
        1);
    add(paperSuggestion, pill("忽略", 12, FAINT, INK, this::dismissSuggestion), 62, 34, 0);
    paperSuggestion.setVisibility(View.GONE);
    add(root, paperSuggestion, F, 34, 0);
    gap(root, 0, 6);
    present(root);
    refreshTray();
    startCamera();
  }

  private void fitPreview(int vw, int vh) {
    if (vw <= 0 || vh <= 0 || previewPanel == null || texture == null || scene != SCAN) return;
    int w = Math.min(vw, (int) Math.round(vh * previewRatio));
    int h = (int) Math.round(w / previewRatio);
    if (w < 1 || h < 1) return;
    ViewGroup.LayoutParams lp = previewPanel.getLayoutParams();
    if (lp.width != w || lp.height != h) {
      lp.width = w;
      lp.height = h;
      previewPanel.setLayoutParams(lp);
    }
    // TextureView accounts for the sensor mount. Handle a rotated default display on tablets.
    if (previewRotation != 0) {
      Matrix m = new Matrix();
      if (previewRotation % 180 != 0) m.setScale(h / (float) w, w / (float) h, w * .5f, h * .5f);
      m.postRotate(-previewRotation, w * .5f, h * .5f);
      texture.setTransform(m);
    }
  }

  public void configured(CameraEngine source, double ratio, String summary) {
    if (source != camera || scene != SCAN) return;
    cameraDescription = summary;
    previewRatio = ratio;
    View parent = (View) previewPanel.getParent();
    fitPreview(parent.getWidth(), parent.getHeight());
    if (source.compatible()) tip(summary + "，已切换兼容模式");
    focusButton.setAlpha(source.lockAvailable() ? 1 : .6f);
    updateStyle();
  }

  private void startCamera() {
    if (!active
        || scene != SCAN
        || camera != null
        || texture == null
        || !texture.isAvailable()
        || isFinishing()) return;
    if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
      permissionView.setVisibility(View.VISIBLE);
      status.setText("仅在扫描取景时使用后置相机");
      if (!requesting && !denied) {
        requesting = true;
        requestPermissions(new String[] {Manifest.permission.CAMERA}, CAMERA);
      }
      return;
    }
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    permissionView.setVisibility(View.GONE);
    camera =
        new CameraEngine(
            this,
            texture.getSurfaceTexture(),
            this,
            screen,
            mode,
            DELAYS[wait],
            ev,
            shutter,
            compatibility);
    camera.screen(screen, targetRatio, smart);
    camera.checkOcclusion = checkOcclusion;
    camera.allowPartial = allowPartial;
    camera.start();
    auto = false;
    showAuto();
  }

  private void stopCamera() {
    shutter = 0;
    if (camera != null) {
      camera.close();
      camera = null;
    }
    corners = null;
    auto = false;
    if (scene == SCAN && overlay != null) {
      overlay.outline(null, false, false);
      showAuto();
      lockButton.setSelected(false);
      focusButton.setSelected(false);
      lockButton.setText("锁框");
      focusButton.setText("锁焦");
      lockButton.setTextColor(WHITE);
      focusButton.setTextColor(WHITE);
    }
  }

  public void onRequestPermissionsResult(int req, String[] permissions, int[] grant) {
    super.onRequestPermissionsResult(req, permissions, grant);
    if (req == CAMERA) {
      requesting = false;
      denied = grant.length == 0 || grant[0] != PackageManager.PERMISSION_GRANTED;
      if (!denied) startCamera();
    }
  }

  public boolean space() {
    if (library.queued.get() >= (lowMemory || mode == Vision.DEPTH ? 2 : 4)) return false;
    long now = SystemClock.elapsedRealtime();
    if (now > nextSpaceCheck) {
      nextSpaceCheck = now + 2000;
      enoughSpace = library.base.getUsableSpace() > 70000000;
      if (!enoughSpace)
        main.post(
            () -> {
              pauseAuto();
              tip("存储空间不足，请先释放空间");
            });
    }
    return enoughSpace;
  }

  public void state(CameraEngine source, Quad q, String note, boolean ready, boolean locked) {
    if (camera != source || scene != SCAN || overlay.drag >= 0 || locked != source.locked()) return;
    corners = q;
    restarts = 0;
    overlay.focusing = note.equals("正在对焦");
    overlay.outline(q, ready, locked);
    // Upgrades may intentionally retain paper mode. Offer a single optional
    // switch outside the viewfinder instead of changing the chosen mode.
    if (!suggested) {
      if (!smart
          && !screen
          && !locked
          && (inheritedPaper || (ready && Formats.infer(q, previewRatio, 1) > 0))) screenFrames++;
      else screenFrames = 0;
      if (screenFrames >= 3) {
        captureHelp.setVisibility(View.GONE);
        paperSuggestion.setVisibility(View.VISIBLE);
        suggested = true;
        prefs.edit().putBoolean("paperSuggestionSeen", true).apply();
      }
    }
    if (SystemClock.elapsedRealtime() > statusUntil) {
      if (!TextUtils.equals(status.getText(), note)) status.setText(note);
      status.setTextColor(ready ? MINT : WHITE);
    }
    boolean frozen = camera.frozen();
    if (frozen != focusButton.isSelected()) {
      focusButton.setSelected(frozen);
      focusButton.setText(frozen ? "解焦" : "锁焦");
      focusButton.setTextColor(frozen ? MINT : WHITE);
    }
    if (locked != lockButton.isSelected()) {
      lockButton.setSelected(locked);
      lockButton.setText(locked ? "解框" : "锁框");
      lockButton.setTextColor(locked ? MINT : WHITE);
    }
  }

  public void interrupted(CameraEngine source, String why) {
    if (camera != source || scene != SCAN) return;
    boolean switchMode = source.fallbackNeeded();
    if (switchMode) {
      compatibility = true;
      prefs.edit().putBoolean("compat", true).apply();
    }
    stopCamera();
    int gen = generation;
    if (++restarts <= 2) {
      tip(switchMode ? "本页未保存，切换兼容模式后请重拍" : "相机连接中断，正在重试");
      main.postDelayed(
          () -> {
            if (active && gen == generation && scene == SCAN && camera == null) {
              // A disconnected HAL can leave the old texture producer attached.
              int tries = restarts;
              scan();
              restarts = tries;
              if (switchMode) toast("上次照片未保存，已切换兼容模式，请重拍");
            }
          },
          850);
    } else {
      status.setText(why + "，点快门重试");
    }
  }

  public void failure(CameraEngine source, String why) {
    if (camera == source) {
      tip(why);
      if (auto) toggleAuto();
    }
  }

  public void image(CameraEngine source, byte[] data, CameraEngine.Shot shot) {
    library.add(
        book,
        data,
        shot.q,
        shot.rot,
        shot.phone,
        shot.mode,
        shot.find,
        shot.extra.clone(),
        shot.ratio);
    Arrays.fill(shot.extra, null);
    if (scene == SCAN && source == camera) {
      overlay.flash();
      tip("第 " + book.pages.size() + " 页已拍摄");
      statusUntil = SystemClock.elapsedRealtime() + 590;
    }
    changed();
  }

  private void shoot() {
    if (camera == null) {
      startCamera();
      return;
    }
    if (!space()) {
      tip(enoughSpace ? "后台正在处理，请稍候" : "存储空间不足");
      return;
    }

    if (overlay.drag < 0 && !camera.capture(false)) tip("相机准备中");
  }

  private boolean canLeave() {
    if (camera != null && camera.shooting()) {
      tip("正在接收照片，请稍候");
      return false;
    }
    return true;
  }

  private void showAuto() {
    autoButton.setText(auto ? "停止连拍" : "自动连拍");
    autoButton.setTextColor(auto ? INK : MINT);
    autoButton.setBackground(bg(auto ? MINT : 0xff173e36, 24));
  }

  private void toggleAuto() {
    if (camera == null) {
      startCamera();
      return;
    }
    auto = !auto;
    camera.automatic(auto);
    showAuto();
    tip(auto ? (allowPartial ? "局部连拍已开启" : "画面稳定后自动拍摄") : "已停止自动连拍");
  }

  private void toggleFocus() {
    if (camera != null && !camera.shooting()) {
      if (!camera.lockAvailable()) {
        tip("此相机不支持手动锁焦");
        return;
      }
      boolean enable = !camera.frozen();
      camera.freezeFocus(enable);
      tip(enable ? "已请求锁定焦距，点按画面可重对焦" : "已恢复连续对焦");
    }
  }

  private void toggleFrame() {
    if (camera == null || camera.shooting()) return;
    if (camera.locked()) {
      camera.fixed(null);
      tip("恢复自动识别");
    } else {
      pauseAuto();
      if (corners == null) {
        double half = Math.min(.43, .43 * (screen ? targetRatio : .707) / previewRatio);
        corners = new Quad(.5 - half, .07, .5 + half, .07, .5 + half, .93, .5 - half, .93);
      }
      camera.fixed(corners);
      overlay.outline(corners, false, true);
      tip("已锁框，可拖动四角调整");
    }
  }

  private void updateStyle() {
    String text =
        mode == Vision.DEPTH && camera != null && !camera.depthAvailable()
            ? "单帧高清"
            : Vision.MODES[mode];
    objectButton.setText(
        (smart ? "智能" : screen ? Formats.label(true, targetRatio, true) : "纸张") + " ▾");
    style.setText(text + " ▾");
  }

  private void apply() {
    prefs
        .edit()
        .putBoolean("phone", screen)
        .putBoolean("smart", smart)
        .putFloat("targetRatio", (float) targetRatio)
        .putInt("style", mode)
        .putInt("wait", wait)
        .putInt("ev", ev)
        .apply();
    if (camera != null) camera.settings(mode, DELAYS[wait], ev, shutter);
    updateStyle();
  }

  private void pauseAuto() {
    if (auto && camera != null) toggleAuto();
  }

  private void dismissSuggestion() {
    if (paperSuggestion != null) {
      paperSuggestion.setVisibility(View.GONE);
      captureHelp.setVisibility(View.VISIBLE);
    }
    screenFrames = 0;
  }

  private void changeObject(boolean adaptive, boolean isPhone, double ratio) {
    dismissSuggestion();
    inheritedPaper = false;
    smart = adaptive;
    screen = isPhone;
    targetRatio = ratio;
    corners = null;
    if (camera != null) camera.screen(screen, targetRatio, smart);
    apply();
    tip(smart ? "智能识别屏幕和纸张" : Formats.label(screen, targetRatio, false));
  }

  private void chooseObject() {
    if (!canLeave()) return;
    pauseAuto();
    choose(
        "扫描对象",
        new String[] {"智能识别", "iPhone Air", "iPhone 17 Pro Max", "其他屏幕或平板", "纸张 / 自由比例"},
        new String[] {
          "按画面形状区分长屏和文档",
          "1260 × 2736 · 黑白页面通用",
          "1320 × 2868 · 黑白页面通用",
          "常见比例或自定义分辨率",
          "按四角取景，不固定比例"
        },
        smart
            ? 0
            : !screen
                ? 4
                : Math.abs(targetRatio - Formats.AIR) < .00001
                    ? 1
                    : Math.abs(targetRatio - Quad.PHONE) < .00001 ? 2 : 3,
        i -> {
          if (i == 3)
            chooseRatio(screen, targetRatio, (phone, shape) -> changeObject(false, phone, shape));
          else
            changeObject(i == 0, i != 4, i == 1 ? Formats.AIR : i == 2 ? Quad.PHONE : targetRatio);
        });
  }

  private void chooseMode() {
    if (!canLeave()) return;
    pauseAuto();
    choose(
        "成像方式",
        Vision.MODES,
        Vision.EXPLAIN,
        mode,
        i -> {
          if (i == Vision.DEPTH && camera != null && !camera.depthAvailable()) {
            tip("当前相机无法分焦拍摄，建议使用高清");
            return;
          }
          mode = i;
          apply();
          if (mode == Vision.DEPTH) tip("保持不动，拍完再翻页");
        });
  }

  interface Pick {
    void pick(int i);
  }

  private AlertDialog.Builder dialog() {
    return new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert);
  }

  private void choose(String title, String[] names, String[] details, int selected, Pick p) {
    LinearLayout list = layout(true);
    list.setPadding(d(10), d(8), d(10), d(12));
    ScrollView sv = new ScrollView(this);
    sv.addView(list);
    AlertDialog a = dialog().setTitle(title).setView(sv).create();
    for (int i = 0; i < names.length; i++) {
      LinearLayout row = layout(false);
      row.setPadding(d(15), d(12), d(10), d(12));
      if (selected == i) row.setBackground(bg(0xff1d4037, 16));
      LinearLayout col = layout(true);
      add(row, col, 0, W, 1);
      TextView name = label(names[i], 16, selected == i ? MINT : WHITE, true);
      name.setGravity(Gravity.CENTER_VERTICAL);
      add(col, name, F, 24, 0);
      if (details != null) {
        TextView detail = label(details[i], 12, FAINT, false);
        detail.setSingleLine(false);
        detail.setGravity(Gravity.START);
        gap(col, 0, 4);
        add(col, detail, F, W, 0);
      }
      if (selected == i) {
        Icon check = new Icon(this, "done", "已选择");
        check.tint(MINT);
        add(row, check, 37, 37, 0);
      }
      final int x = i;
      click(
          row,
          () -> {
            a.dismiss();
            p.pick(x);
          });
      add(list, row, F, W, 0);
    }
    a.show();
  }

  interface PickRatio {
    void pick(boolean isPhone, double ratio);
  }

  private void chooseRatio(boolean isPhone, double ratio, PickRatio action) {
    choose(
        "被拍屏幕或纸张",
        Formats.TITLES,
        Formats.NOTES,
        Formats.index(isPhone, ratio),
        index -> {
          if (index < Formats.RATIOS.length) {
            action.pick(true, Formats.RATIOS[index]);
            return;
          }
          if (index > Formats.RATIOS.length) {
            action.pick(false, ratio);
            return;
          }
          LinearLayout panel = layout(true);
          panel.setPadding(d(18), d(10), d(18), 0);
          add(panel, label("输入被拍屏幕的宽和高，横竖均可", 13, FAINT, false), F, 38, 0);
          LinearLayout row = layout(false);
          add(panel, row, F, 60, 0);
          EditText[] fields = {new EditText(this), new EditText(this)};
          for (int i = 0; i < 2; i++) {
            if (i > 0) add(row, label("×", 18, FAINT, false), 32, 50, 0);
            fields[i].setInputType(InputType.TYPE_CLASS_NUMBER);
            fields[i].setHint(i == 0 ? "宽度" : "高度");
            fields[i].setFilters(new InputFilter[] {new InputFilter.LengthFilter(5)});
            int previous = prefs.getInt("custom" + i, 0);
            if (previous > 0) fields[i].setText("" + previous);
            fields[i].setSelectAllOnFocus(true);
            add(row, fields[i], 0, 50, 1);
          }
          AlertDialog dlg =
              dialog()
                  .setTitle("自定义分辨率")
                  .setView(panel)
                  .setNegativeButton("取消", null)
                  .setPositiveButton("使用", null)
                  .show();
          dlg.getButton(AlertDialog.BUTTON_POSITIVE)
              .setOnClickListener(
                  v -> {
                    try {
                      int a = Integer.parseInt(fields[0].getText().toString()),
                          b = Integer.parseInt(fields[1].getText().toString());
                      double target = Formats.custom(a, b);
                      prefs.edit().putInt("custom0", a).putInt("custom1", b).apply();
                      dlg.dismiss();
                      action.pick(true, target);
                    } catch (IllegalArgumentException ex) {
                      fields[0].setError("请输入有效尺寸，长边至多为短边的 4 倍");
                    }
                  });
        });
  }

  private void settings() {
    if (!canLeave()) return;
    pauseAuto();
    String[] names = {
      "扫描对象", "连拍稳定时间", "曝光补偿", "防条纹快门", "拍摄兼容性", "拍摄小贴士", "关于映页", "连拍遮挡检测", "近拍缺边时"
    };
    String[] desc = {
      smart ? "智能识别" : Formats.label(screen, targetRatio, false),
      SPEEDS[wait],
      String.format(Locale.US, "%+.1f EV", ev / 6.),
      shutter == 0 ? "自动曝光" : "1/" + shutter + " 秒 · 固定曝光",
      cameraDescription,
      "斜拍、锁框、对焦与翻页",
      "1.3.1  ·  本机处理  ·  开源许可",
      checkOcclusion ? "已开启 · 检查是否有物体跨过边框" : "已关闭 · 仍检查稳定性和清晰度",
      allowPartial ? "允许局部连拍 · 保存可见区域" : "等待四边入镜 · 手动快门仍可用"
    };
    choose(
        "拍摄设置",
        names,
        desc,
        -1,
        i -> {
          switch (i) {
            case 0:
              chooseObject();
              break;
            case 1:
              choose(
                  "稳定后自动拍摄",
                  SPEEDS,
                  null,
                  wait,
                  k -> {
                    wait = k;
                    apply();
                  });
              break;
            case 2:
              if (camera != null && !camera.exposureAvailable()) {
                tip("此相机不支持曝光补偿");
                return;
              }
              choose(
                  "曝光补偿",
                  new String[] {
                    "−1 EV", "−0.7 EV", "−0.3 EV", "0 EV", "+0.3 EV", "+0.7 EV", "+1 EV"
                  },
                  null,
                  ev / 2 + 3,
                  k -> {
                    ev = (k - 3) * 2;
                    apply();
                  });
              break;
            case 3:
              int selected = 0;
              for (int k = 0; k < SHUTTER.length; k++) if (shutter == SHUTTER[k]) selected = k;
              choose(
                  "先对准屏幕再选快门",
                  new String[] {"自动曝光", "1/50 秒", "1/60 秒", "1/100 秒", "1/120 秒", "1/240 秒"},
                  null,
                  selected,
                  k -> {
                    if (camera == null || !camera.speedSupported(SHUTTER[k])) {
                      tip("不支持该快门，当前设置未改动");
                      return;
                    }
                    shutter = SHUTTER[k];
                    apply();
                    tip(shutter == 0 ? "已恢复自动曝光" : "固定曝光，亮度变化时请重新测光");
                  });
              break;
            case 4:
              choose(
                  "拍照方式",
                  new String[] {"自动 · 优先相机直出", "兼容拍照"},
                  new String[] {"优先使用主摄的高分辨率照片，拍摄异常时切换兼容模式", "从预览数据编码，分辨率可能较低，适合直出失败的设备"},
                  compatibility ? 1 : 0,
                  k -> {
                    compatibility = k == 1;
                    prefs.edit().putBoolean("compat", compatibility).apply();
                    stopCamera();
                    int gen = generation;
                    main.postDelayed(
                        () -> {
                          if (gen == generation && active && scene == SCAN) scan();
                        },
                        350);
                  });
              break;
            case 8:
              choose(
                  "近拍缺边时",
                  new String[] {"等待四边入镜", "允许局部连拍"},
                  new String[] {"自动连拍等画面拍全，手动快门可拍局部", "只校正画面内的内容，缺失部分无法恢复"},
                  allowPartial ? 1 : 0,
                  k -> {
                    allowPartial = k == 1;
                    prefs.edit().putBoolean("partialBurst", allowPartial).apply();
                    if (camera != null) camera.allowPartial = allowPartial;
                    tip(allowPartial ? "允许局部连拍" : "连拍将等待四边入镜");
                  });
              break;
            case 7:
              choose(
                  "连拍遮挡检测",
                  new String[] {"开启", "关闭"},
                  new String[] {"检测持续跨过屏幕边框的遮挡", "翻拍复杂照片时可关闭，手动快门始终可用"},
                  checkOcclusion ? 0 : 1,
                  k -> {
                    checkOcclusion = k == 0;
                    prefs.edit().putBoolean("guard", checkOcclusion).apply();
                    if (camera != null) camera.checkOcclusion = checkOcclusion;
                    tip(checkOcclusion ? "已开启遮挡检测" : "已关闭遮挡检测");
                  });
              break;
            case 5:
              dialog()
                  .setTitle("斜拍清晰的小技巧")
                  .setMessage(
                      "让四边都留出一点空隙。出现缺边提示时先后退，或到设置允许局部连拍。轻点远端靠中间的一行小字，确认清楚再锁焦。\n\n"
                          + "拍手机请点顶部的扫描对象，选择智能识别或被拍手机的型号。黑底页面可直接锁框，拖动四角调整。移动任一手机后请解框并重新对焦。\n\n"
                          + "连拍时等翻页结束再移动。出现彩纹时稍微改变距离，有横条时试用防条纹快门。遇到遮挡误判可手动拍摄，或在设置中关闭连拍遮挡检测。\n\n"
                          + "旧文档点「重找边」后可自动筛选疑似错框页，生成副本。标注「局部」的页面未拍全，缺失内容需补拍。")
                  .setPositiveButton("知道了", null)
                  .show();
              break;
            case 6:
              dialog()
                  .setTitle("映页扫描 1.3.1")
                  .setMessage(
                      "Android 8.0 及以上 · "
                          + Build.SUPPORTED_ABIS[0]
                          + "\n\n"
                          + "相机图像仅在本机处理。卸载前请导出重要文档。未申请联网权限。\n\n"
                          + "OpenCV 4.13.0 · Apache License 2.0")
                  .setPositiveButton("确定", null)
                  .setNeutralButton("查看许可", (a, b) -> license())
                  .show();
              break;
          }
        });
  }

  private void license() {
    try (InputStream in = getAssets().open("OpenCV-LICENSE.txt");
        Scanner s = new Scanner(in, "UTF-8")) {
      dialog()
          .setTitle("OpenCV")
          .setMessage(s.useDelimiter("\\A").next())
          .setPositiveButton("关闭", null)
          .show();
    } catch (Exception e) {
      toast("许可文件暂时不可用");
    }
  }

  private void changed() {
    if (isFinishing() || isDestroyed()) return;
    if (scene == SCAN) refreshTray();
    if (scene == GRID && adapter != null) {
      adapter.notifyDataSetChanged();
      gridText();
    }
    if (scene == VIEW && current != null) loadCurrent();
  }

  private void refreshTray() {
    if (count == null) return;
    int n = book.pages.size();
    count.setText("" + n);
    count.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
    String key = "";
    File file = null;
    for (int i = n - 1; i >= 0; i--) {
      Page p = book.pages.get(i);
      if (p.ready()) {
        file = p.thumb();
        key = file.getPath();
        break;
      }
    }
    if (n > 0 && !book.pages.get(n - 1).error.isEmpty()) tip(book.pages.get(n - 1).error);
    if (!thumbKey.equals(key)) {
      thumbKey = key;
      loadThumb(thumbnail, file);
    }
  }

  private static Bitmap decode(File f, int maximum, int rotation) {
    BitmapFactory.Options o = new BitmapFactory.Options();
    o.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(f.getPath(), o);
    o.inJustDecodeBounds = false;
    o.inSampleSize = 1;
    while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > maximum * 1.42) o.inSampleSize *= 2;
    Bitmap img = BitmapFactory.decodeFile(f.getPath(), o);
    if (rotation == 0 || img == null) return img;
    Matrix m = new Matrix();
    m.postRotate(rotation);
    Bitmap u = Bitmap.createBitmap(img, 0, 0, img.getWidth(), img.getHeight(), m, true);
    if (u != img) img.recycle();
    return u;
  }

  private void loadThumb(ImageView view, File file) {
    if (file != null && file.equals(view.getTag()) && view.getDrawable() != null) return;
    view.setTag(file);
    view.setImageDrawable(null);
    if (file == null) return;
    int gen = generation;
    library.thumbs.execute(
        () -> {
          Bitmap b = BitmapFactory.decodeFile(file.getPath());
          main.post(
              () -> {
                if (gen == generation && file.equals(view.getTag())) view.setImageBitmap(b);
              });
        });
  }

  private LinearLayout header(LinearLayout root, String name, Runnable back) {
    LinearLayout h = layout(false);
    h.setPadding(d(5), d(4), d(10), 0);
    add(root, h, F, 60, 0);
    add(h, icon("back", "返回", back), 44, 44, 0);
    TextView title = label(name, 18, WHITE, true);
    title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
    add(h, title, 0, 46, 1);
    return h;
  }

  private static final int CONVERT = 5;
  private int scanStyle = ScanCopy.COLOR, scanIndex;
  private volatile int previewSerial;
  private boolean compareOriginal;
  private Bitmap beforePreview, afterPreview;
  private String scanPreviewKey = "";
  private final BitSet selected = new BitSet();
  private TextView scanLabel, copyAction, selectionButton, barTrim, scanHint;
  private TextView[] styles;
  private int topTrim, bottomTrim, leftTrim, rightTrim;
  private final AtomicBoolean cancelCopy = new AtomicBoolean();

  private void convert(Page only) {
    if (book.pages.isEmpty()) {
      importPhoto();
      return;
    }
    if (book.busy()) {
      toast("页面处理中，完成后可转扫描");
      return;
    }
    if (book.readyCount() != book.pages.size() && only == null) {
      toast("请先重试未完成的页面");
      return;
    }
    setScene(CONVERT);
    selected.clear();
    scanIndex = only == null ? 0 : book.pages.indexOf(only);
    if (only == null) selected.set(0, book.pages.size());
    else selected.set(scanIndex);
    topTrim = bottomTrim = leftTrim = rightTrim = 0;
    compareOriginal = false;
    scanStyle = ScanCopy.GRAY;
    LinearLayout root = layout(true);
    root.setBackgroundColor(INK);
    LinearLayout head = header(root, "转扫描", this::grid);
    selectionButton = pill("", 13, MINT, SOFT, this::selectPages);
    add(head, selectionButton, W, 36, 0);
    FrameLayout box = new FrameLayout(this);
    box.setBackgroundColor(0xff070b0d);
    add(root, box, F, 0, 1);
    editor = new Editor(this, Quad.FULL, false);
    place(box, editor, F, F, Gravity.CENTER, 0, 4);
    TextView compare =
        pill(
            "按住对比",
            12,
            WHITE,
            0xd9243034,
            () -> {
              compareOriginal = !compareOriginal;
              refreshScan();
            });
    compare.setContentDescription("按住查看转换前，松开恢复扫描预览");
    compare.setOnTouchListener(
        (v, event) -> {
          int action = event.getActionMasked();
          if (action == MotionEvent.ACTION_DOWN
              || action == MotionEvent.ACTION_UP
              || action == MotionEvent.ACTION_CANCEL) {
            compareOriginal = action == MotionEvent.ACTION_DOWN;
            compare.setText(compareOriginal ? "原图" : "按住对比");
            refreshScan();
          }
          return true;
        });
    place(box, compare, 82, 36, Gravity.BOTTOM | Gravity.END, 10, 12);
    LinearLayout nav = layout(false);
    add(root, nav, F, 43, 0);
    add(nav, icon("back", "上一张预览", () -> advanceScan(-1)), 44, 41, 0);
    scanLabel = label("", 14, WHITE, true);
    add(nav, scanLabel, 0, 39, 1);
    click(scanLabel, this::selectPages);
    add(nav, icon("next", "下一张预览", () -> advanceScan(1)), 44, 41, 0);
    LinearLayout line = layout(false);
    line.setPadding(d(12), 0, d(12), 0);
    add(root, line, F, 49, 0);
    styles = new TextView[3];
    for (int i = 0; i < 3; i++) {
      if (i > 0) gap(line, 6, 0);
      int chosen = i + ScanCopy.COLOR;
      styles[i] =
          pill(
              ScanCopy.NAMES[i],
              13,
              WHITE,
              SOFT,
              () -> {
                scanStyle = chosen;
                refreshScan();
              });
      add(line, styles[i], 0, 38, 1);
    }
    scanHint = label("", 12, FAINT, false);
    add(root, scanHint, F, 30, 0);
    LinearLayout bottom = layout(false);
    bottom.setPadding(d(14), d(6), d(14), d(5));
    add(root, bottom, F, 62, 0);
    barTrim = pill("裁边", 13, WHITE, SOFT, this::bands);
    add(bottom, barTrim, 0, 47, 1);
    gap(bottom, 9, 0);
    copyAction = pill("", 15, INK, MINT, this::commitScan);
    add(bottom, copyAction, 0, 47, 1.68f);
    add(root, label("生成新文档，保留原图和原文档", 12, FAINT, false), F, 32, 0);
    present(root);
    refreshScan();
  }

  private void advanceScan(int dir) {
    int k = dir > 0 ? selected.nextSetBit(scanIndex + 1) : selected.previousSetBit(scanIndex - 1);
    if (k < 0) k = dir > 0 ? selected.nextSetBit(0) : selected.length() - 1;
    if (k >= 0 && k != scanIndex) {
      scanIndex = k;
      refreshScan();
    }
  }

  private void selectPages() {
    EditText range = new EditText(this);
    range.setSingleLine();
    range.setHint("例如 1-3,5,8");
    if (selected.cardinality() == book.pages.size())
      range.setText(book.pages.size() == 1 ? "1" : "1-" + book.pages.size());
    else {
      StringJoiner join = new StringJoiner(",");
      for (int i = selected.nextSetBit(0); i >= 0; ) {
        int end = selected.nextClearBit(i);
        join.add(end == i + 1 ? String.valueOf(i + 1) : (i + 1) + "-" + end);
        i = selected.nextSetBit(end);
      }
      range.setText(join.toString());
    }
    range.selectAll();
    LinearLayout panel = layout(true);
    panel.setPadding(d(18), d(8), d(18), 0);
    add(panel, label("共 " + book.pages.size() + " 页，按原顺序生成副本", 13, FAINT, false), F, 34, 0);
    add(panel, range, F, 56, 0);
    LinearLayout row = layout(false);
    add(panel, row, F, 50, 0);
    add(row, pill("当前页", 13, MINT, SOFT, () -> range.setText("" + (scanIndex + 1))), 0, 36, 1);
    gap(row, 10, 0);
    add(row, pill("全部", 13, MINT, SOFT, () -> range.setText("1-" + book.pages.size())), 0, 36, 1);
    AlertDialog a =
        dialog()
            .setTitle("选择要转换的页面")
            .setView(panel)
            .setNegativeButton("取消", null)
            .setPositiveButton("应用", null)
            .show();
    a.getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              try {
                BitSet parsed = ScanCopy.parse(range.getText().toString(), book.pages.size());
                for (int idx = parsed.nextSetBit(0); idx >= 0; idx = parsed.nextSetBit(idx + 1))
                  if (!book.pages.get(idx).ready()) {
                    range.setError("第 " + (idx + 1) + " 页未就绪");
                    return;
                  }
                selected.clear();
                selected.or(parsed);
                scanIndex = selected.nextSetBit(0);
                a.dismiss();
                refreshScan();
              } catch (IllegalArgumentException e) {
                range.setError("请输入有效页码，例如 1-3,5");
              }
            });
  }

  private Quad cropMargins() {
    return ScanCopy.crop(topTrim, bottomTrim, leftTrim, rightTrim);
  }

  private void bands() {
    String[] names = {"保留全页", "仅去状态栏", "去顶底栏和黑边", "正文区域", "自定义四边"};
    String[] notes = {
      "不裁剪任何内容", "裁掉顶部 6%", "上 6%、下 3%、左右各 1%", "上 12%、下 7%、左右各 2%", "单独调整每一条边的裁剪百分比"
    };
    int[] top = {0, 6, 6, 12}, bottom = {0, 0, 3, 7}, sides = {0, 0, 1, 2};
    int id = 4;
    for (int i = 0; i < 4; i++)
      if (top[i] == topTrim
          && bottom[i] == bottomTrim
          && leftTrim == sides[i]
          && rightTrim == sides[i]) id = i;
    choose(
        "按预览裁剪所选页面",
        names,
        notes,
        id,
        k -> {
          if (k < 4) {
            topTrim = top[k];
            bottomTrim = bottom[k];
            leftTrim = rightTrim = sides[k];
            refreshScan();
            return;
          }
          LinearLayout opts = layout(true);
          opts.setPadding(d(18), d(10), d(18), 0);
          ScrollView panel = new ScrollView(this);
          panel.addView(opts);
          SeekBar[] sliders = new SeekBar[4];
          int[] trims = {topTrim, bottomTrim, leftTrim, rightTrim};
          String[] sidesLabel = {"顶部", "底部", "左侧", "右侧"};
          for (int i = 0; i < 4; i++) {
            int start = trims[i];
            String side = sidesLabel[i];
            TextView val = label(side + "   " + start + "%", 14, WHITE, false);
            add(opts, val, F, 26, 0);
            sliders[i] = new SeekBar(this);
            sliders[i].setMax(35);
            sliders[i].setProgress(start);
            add(opts, sliders[i], F, 43, 0);
            sliders[i].setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                  public void onProgressChanged(SeekBar b, int v, boolean user) {
                    val.setText(side + "   " + v + "%");
                  }

                  public void onStartTrackingTouch(SeekBar b) {}

                  public void onStopTrackingTouch(SeekBar b) {}
                });
          }
          dialog()
              .setTitle("自定义裁边")
              .setView(panel)
              .setNegativeButton("取消", null)
              .setPositiveButton(
                  "预览",
                  (a, b) -> {
                    topTrim = sliders[0].getProgress();
                    bottomTrim = sliders[1].getProgress();
                    leftTrim = sliders[2].getProgress();
                    rightTrim = sliders[3].getProgress();
                    refreshScan();
                  })
              .show();
        });
  }

  private void refreshScan() {
    if (scene != CONVERT || selected.isEmpty()) return;
    int size = selected.cardinality();
    selectionButton.setText("选页  " + size + " / " + book.pages.size() + "  ▾");
    scanLabel.setText(
        "第 "
            + (scanIndex + 1)
            + " 页"
            + (topTrim + bottomTrim + leftTrim + rightTrim == 0
                ? ""
                : "   ·   上"
                    + topTrim
                    + " 下"
                    + bottomTrim
                    + " 左"
                    + leftTrim
                    + " 右"
                    + rightTrim
                    + " %"));
    copyAction.setText("生成扫描件  ·  " + size + " 页");
    barTrim.setText(topTrim + bottomTrim + leftTrim + rightTrim == 0 ? "裁边 ▾" : "调裁边 ▾");
    scanHint.setText(ScanCopy.HELP[scanStyle - ScanCopy.COLOR]);
    for (int i = 0; i < styles.length; i++) {
      boolean chosen = i + ScanCopy.COLOR == scanStyle;
      styles[i].setBackground(bg(chosen ? 0xff19483d : SOFT, 17));
      styles[i].setTextColor(chosen ? MINT : WHITE);
    }
    Page page = book.pages.get(scanIndex);
    final boolean processed = !compareOriginal;
    final int style = scanStyle, task = ++previewSerial;
    final Quad crop = cropMargins();
    String previewKey = page.image().getPath() + "/" + style + "/" + crop;
    if (!previewKey.equals(scanPreviewKey)) {
      scanPreviewKey = previewKey;
      beforePreview = afterPreview = null;
    }
    Bitmap cached = processed ? afterPreview : beforePreview;
    if (cached != null) {
      editor.bitmap(cached);
      return;
    }
    library.thumbs.execute(
        () -> {
          if (task != previewSerial || scene != CONVERT) return;
          try {
            Bitmap bitmap = ScanCopy.preview(page, style, crop, processed);
            main.post(
                () -> {
                  if (task != previewSerial || scene != CONVERT) {
                    bitmap.recycle();
                    return;
                  }
                  if (processed) afterPreview = bitmap;
                  else beforePreview = bitmap;
                  editor.bitmap(bitmap);
                });
          } catch (Exception | OutOfMemoryError e) {
            main.post(
                () -> {
                  if (scene == CONVERT) toast("预览失败，请检查图片");
                });
          }
        });
  }

  private void commitScan() {
    if (exporting || selected.isEmpty()) return;
    final ArrayList<Page> pages = new ArrayList<>();
    for (int idx = selected.nextSetBit(0); idx >= 0; idx = selected.nextSetBit(idx + 1))
      pages.add(book.pages.get(idx));
    int style = scanStyle;
    String title = book.name;
    Quad crop = cropMargins();
    cancelProgress("正在生成扫描件");
    library.render.execute(
        () -> {
          try {
            Vision.load();
            File out =
                ScanCopy.create(
                    library,
                    title,
                    pages,
                    style,
                    crop,
                    cancelCopy,
                    n ->
                        main.post(
                            () -> {
                              if (waitDialog != null && !cancelCopy.get())
                                waitDialog.setMessage("已完成 " + n + " / " + pages.size() + " 页");
                            }));
            main.post(
                () -> {
                  endProgress();
                  if (isDestroyed() || isFinishing()) return;
                  book = library.open(out);
                  grid();
                  toast("已保存扫描副本，原文档保留在文档库");
                });
          } catch (Exception | OutOfMemoryError e) {
            Log.w(TAG, "copy", e);
            main.post(
                () -> {
                  endProgress();
                  if (!isDestroyed()) toast(cancelCopy.get() ? "已取消，原文档未改动" : "转换失败，请检查可用空间");
                });
          }
        });
  }

  private void grid() {
    if (!canLeave()) return;
    setScene(GRID);
    LinearLayout root = layout(true);
    root.setBackgroundColor(INK);
    LinearLayout head = header(root, book.name, this::scan);
    add(head, icon("edit", "重命名", this::rename), 42, 42, 0);
    add(head, icon("folder", "文档库", this::books), 42, 42, 0);
    LinearLayout sub = layout(false);
    sub.setPadding(d(16), 0, d(16), 0);
    add(root, sub, F, 41, 0);
    gridSub = label("", 13, FAINT, false);
    gridSub.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
    add(sub, gridSub, 0, F, 1);
    if (!book.pages.isEmpty()) {
      add(sub, pill("重找边", 13, MINT, 0xff194039, this::restorePages), W, 32, 0);
      gap(sub, 6, 0);
    }
    add(sub, pill("导入 ▾", 13, MINT, SOFT, this::importPhoto), W, 32, 0);
    gridText();
    GridView gv = new GridView(this);
    gv.setNumColumns(
        Math.max(3, Math.min(7, getResources().getConfiguration().screenWidthDp / 110)));
    gv.setHorizontalSpacing(d(9));
    gv.setVerticalSpacing(d(11));
    gv.setPadding(d(14), d(14), d(14), d(14));
    gv.setClipToPadding(false);
    gv.setSelector(new ColorDrawable(0));
    gv.setAdapter(adapter = new PageGrid());
    add(root, gv, F, 0, 1);
    gv.setOnItemClickListener(
        (parent, view, index, id) -> {
          Page p = book.pages.get(index);
          if (p.busy) {
            toast("本页正在处理");
            return;
          }
          if (!p.ready()) {
            retry(p);
            return;
          }
          page(p);
        });
    gv.setOnItemLongClickListener(
        (parent, view, index, id) -> {
          pageOptions(book.pages.get(index));
          return true;
        });
    if (book.pages.isEmpty()) {
      gv.setVisibility(View.GONE);
      LinearLayout empty = layout(true);
      add(root, empty, F, 0, 1);
      Icon pic = new Icon(this, "grid", "空文档");
      pic.tint(MINT);
      add(empty, pic, 86, 86, 0);
      add(empty, label("还没有扫描页", 19, WHITE, true), F, 37, 0);
      add(empty, label("拍摄或导入图片，按顺序合成 PDF", 13, FAINT, false), F, 28, 0);
    }
    LinearLayout bar = layout(false);
    bar.setPadding(d(16), 0, d(16), d(8));
    add(root, bar, F, 85, 0);
    add(bar, pill("继续拍摄", 14, WHITE, SOFT, this::scan), 0, 49, 1);
    if (!book.pages.isEmpty()) {
      gap(bar, 7, 0);
      add(bar, pill("转扫描", 14, MINT, 0xff19483d, () -> convert(null)), 0, 49, .95f);
    }
    gap(bar, 11, 0);
    add(bar, pill("导出 PDF", 16, INK, MINT, this::export), 0, 50, 1.25f);
    present(root);
  }

  private void restorePages() {
    if (exporting || book.pages.isEmpty()) return;
    if (book.busy() || book.readyCount() != book.pages.size()) {
      toast("请先完成待处理页面");
      return;
    }
    LinearLayout panel = layout(true);
    panel.setPadding(d(20), d(8), d(20), 0);
    TextView details = label("从原图重新定位屏幕，生成高清副本。原文档不变，拍摄时缺失的部分无法补回。", 14, WHITE, false);
    details.setSingleLine(false);
    details.setGravity(Gravity.START);
    add(panel, details, F, W, 0);
    gap(panel, 0, 12);
    double[] aspect = {targetRatio};
    TextView target = pill(Formats.label(true, aspect[0], false) + "  ▾", 14, MINT, SOFT, () -> {});
    click(
        target,
        () ->
            chooseRatio(
                true,
                aspect[0],
                (phone, ratio) -> {
                  if (!phone) {
                    toast("重找边用于屏幕，请选择设备比例");
                    return;
                  }
                  aspect[0] = ratio;
                  target.setText(Formats.label(true, ratio, false) + "  ▾");
                }));
    add(panel, target, F, 44, 0);
    EditText range = new EditText(this);
    range.setHint("留空选全部，或输入 1-3,5");
    range.setSingleLine(true);
    range.setTextSize(15);
    add(panel, range, F, 55, 0);
    TextView inspect = pill("自动筛选疑似错框页", 14, MINT, 0xff194039, () -> {});
    add(panel, inspect, F, 43, 0);
    CheckBox keep = new CheckBox(this);
    keep.setText("其余页按原顺序保留");
    keep.setTextSize(14);
    keep.setTextColor(WHITE);
    keep.setButtonTintList(android.content.res.ColorStateList.valueOf(MINT));
    keep.setChecked(true);
    add(panel, keep, F, 46, 0);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(panel);
    AlertDialog dlg =
        dialog()
            .setTitle("从原图重找边")
            .setView(scroll)
            .setPositiveButton("生成副本", null)
            .setNegativeButton("取消", null)
            .show();
    AtomicBoolean stop = new AtomicBoolean();
    dlg.setOnDismissListener(ignore -> stop.set(true));
    range.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence text, int start, int count, int after) {}

          public void onTextChanged(CharSequence text, int start, int before, int count) {}

          public void afterTextChanged(Editable text) {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                .setText(text.toString().trim().isEmpty() ? "全部生成" : "生成副本");
          }
        });
    click(
        inspect,
        () -> {
          ArrayList<Page> source = new ArrayList<>(book.pages);
          final double aspectHint = aspect[0];
          inspect.setEnabled(false);
          target.setEnabled(false);
          range.setEnabled(false);
          range.setError(null);
          dlg.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
          inspect.setText("检查中  0 / " + source.size());
          library.render.execute(
              () -> {
                try {
                  BitSet found =
                      ScanCopy.inspect(
                          source,
                          aspectHint,
                          stop,
                          count -> {
                            if (count % 5 == 0)
                              main.post(
                                  () -> {
                                    if (!stop.get())
                                      inspect.setText("检查中  " + count + " / " + source.size());
                                  });
                          });
                  main.post(
                      () -> {
                        if (stop.get() || !dlg.isShowing() || isDestroyed()) return;
                        if (found.isEmpty()) {
                          inspect.setText("未找到明显错框，可手动选页");
                          if (range.length() == 0)
                            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setText("全部生成");
                        } else {
                          range.setText(ScanCopy.ranges(found));
                          range.setSelection(0);
                          inspect.setText("已选 " + found.cardinality() + " 页 · 可修改页码");
                        }
                      });
                } catch (Exception | OutOfMemoryError e) {
                  main.post(
                      () -> {
                        if (!stop.get()) inspect.setText("检查中断，请重试或手动选页");
                      });
                } finally {
                  main.post(
                      () -> {
                        if (stop.get() || !dlg.isShowing() || isDestroyed()) return;
                        inspect.setEnabled(true);
                        target.setEnabled(true);
                        range.setEnabled(true);
                        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                      });
                }
              });
        });
    dlg.getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              BitSet repair = null;
              ArrayList<Page> pages = new ArrayList<>();
              try {
                String input = range.getText().toString().trim();
                if (input.isEmpty()) pages.addAll(book.pages);
                else {
                  BitSet selection = ScanCopy.parse(input, book.pages.size());
                  if (keep.isChecked()) {
                    pages.addAll(book.pages);
                    repair = selection;
                  } else {
                    for (int i = selection.nextSetBit(0); i >= 0; i = selection.nextSetBit(i + 1))
                      pages.add(book.pages.get(i));
                  }
                }
              } catch (IllegalArgumentException e) {
                range.setError("请检查页码，当前共 " + book.pages.size() + " 页");
                return;
              }
              dlg.dismiss();
              startRestore(book.name, pages, aspect[0], repair);
            });
  }

  private void startRestore(String title, ArrayList<Page> pages, double aspect, BitSet repair) {
    cancelProgress("正在从原图重找边");
    library.render.execute(
        () -> {
          try {
            Vision.load();
            File out =
                ScanCopy.restore(
                    library,
                    title,
                    pages,
                    aspect,
                    repair,
                    cancelCopy,
                    n ->
                        main.post(
                            () -> {
                              if (waitDialog != null && !cancelCopy.get())
                                waitDialog.setMessage("已完成 " + n + " / " + pages.size() + " 页");
                            }));
            main.post(
                () -> {
                  endProgress();
                  if (isDestroyed() || isFinishing()) return;
                  book = library.open(out);
                  grid();
                  int review = 0, partial = 0;
                  for (Page p : book.pages) {
                    if (p.review) review++;
                    if (p.partial) partial++;
                  }
                  toast(
                      review + partial > 0
                          ? "已生成副本 · "
                              + (review > 0 ? review + " 页待校边  " : "")
                              + (partial > 0 ? partial + " 页只拍到局部" : "")
                          : "已生成高清副本，原文档已保留");
                });
          } catch (Exception | OutOfMemoryError e) {
            Log.w(TAG, "restore", e);
            main.post(
                () -> {
                  endProgress();
                  if (!isDestroyed()) toast(cancelCopy.get() ? "已取消，原文档未改动" : "重找边失败，请检查原图和存储空间");
                });
          }
        });
  }

  private void gridText() {
    int n = book.pages.size();
    int pending = n - book.readyCount();
    int reviews = 0, partial = 0;
    for (Page p : book.pages) {
      if (p.review) reviews++;
      if (p.partial) partial++;
    }
    gridSub.setText(
        "共 "
            + n
            + " 页"
            + (pending > 0
                ? "   ·   " + pending + " 页未完成"
                : reviews > 0
                    ? " · " + reviews + " 待校边"
                    : partial > 0 ? " · " + partial + " 局部" : n > 0 ? " · 长按管理" : ""));
  }

  private final class PageGrid extends BaseAdapter {
    public int getCount() {
      return book.pages.size();
    }

    public Page getItem(int pos) {
      return book.pages.get(pos);
    }

    public long getItemId(int pos) {
      return pos;
    }

    public View getView(int pos, View cell, ViewGroup parent) {
      FrameLayout panel = (FrameLayout) cell;
      if (panel == null) {
        panel = new FrameLayout(MainActivity.this);
        panel.setLayoutParams(new AbsListView.LayoutParams(F, d(165)));
        panel.setBackground(bg(SOFT, 12));
        panel.setClipToOutline(true);
        ImageView im = new ImageView(MainActivity.this);
        im.setScaleType(ImageView.ScaleType.FIT_CENTER);
        place(panel, im, F, F, Gravity.CENTER, 6, 7);
        TextView number = label("", 12, WHITE, true);
        number.setBackground(bg(0xdd0b1215, 7));
        number.setPadding(d(7), 0, d(7), 0);
        place(panel, number, W, 23, Gravity.BOTTOM | Gravity.START, 6, 6);
        place(panel, label("", 12, MINT, false), F, 32, Gravity.CENTER, 2, 0);
      }
      Page p = getItem(pos);
      boolean ok = p.ready();
      TextView tag = (TextView) panel.getChildAt(1);
      tag.setText((pos + 1) + (ok && p.review ? " · 待校边" : ok && p.partial ? " · 局部" : ""));
      tag.setTextColor(ok && (p.review || p.partial) ? 0xffffdb88 : WHITE);
      ((TextView) panel.getChildAt(2)).setText(ok ? "" : p.busy ? "处理中" : "轻点重试");
      loadThumb((ImageView) panel.getChildAt(0), ok ? p.thumb() : null);
      return panel;
    }
  }

  private void retry(Page p) {
    if (!p.raw.exists()) {
      toast("原图不存在，请重新拍摄");
      return;
    }
    library.submit(p, p.q, p.screen, p.mode, p.turns, p.automatic);
    changed();
  }

  private void rename() {
    EditText edit = new EditText(this);
    edit.setSingleLine();
    edit.setText(book.name);
    edit.selectAll();
    edit.setFilters(new InputFilter[] {new InputFilter.LengthFilter(50)});
    dialog()
        .setTitle("文档名称")
        .setView(edit)
        .setNegativeButton("取消", null)
        .setPositiveButton(
            "保存",
            (a, b) -> {
              String title = edit.getText().toString().trim();
              if (!title.isEmpty())
                try {
                  book.rename(title);
                  grid();
                } catch (Exception e) {
                  toast("保存失败");
                }
            })
        .show();
  }

  private void pageOptions(Page p) {
    if (p.busy) {
      toast("请等待本页处理完成");
      return;
    }
    choose(
        "第 " + (book.pages.indexOf(p) + 1) + " 页",
        new String[] {"移动到指定页", "向前一页", "向后一页", "删除此页"},
        null,
        -1,
        i -> {
          int idx = book.pages.indexOf(p);
          if (i == 3) {
            deletePage(p);
            return;
          }
          if (i != 0) {
            movePage(p, idx + (i == 1 ? -1 : 1));
            return;
          }
          EditText edit = new EditText(this);
          edit.setInputType(InputType.TYPE_CLASS_NUMBER);
          edit.setHint("1 – " + book.pages.size());
          dialog()
              .setTitle("移动到第几页")
              .setView(edit)
              .setNegativeButton("取消", null)
              .setPositiveButton(
                  "移动",
                  (a, b) -> {
                    try {
                      movePage(p, Integer.parseInt(edit.getText().toString()) - 1);
                    } catch (Exception ex) {
                      toast("请输入有效页码");
                    }
                  })
              .show();
        });
  }

  private void movePage(Page p, int to) {
    if (to < 0 || to >= book.pages.size()) {
      toast("超出页码范围");
      return;
    }
    int oldIndex = book.pages.indexOf(p);
    book.pages.remove(p);
    book.pages.add(to, p);
    try {
      book.order();
    } catch (Exception e) {
      book.pages.remove(p);
      book.pages.add(oldIndex, p);
      toast("排序保存失败");
    }
    grid();
  }

  private void deletePage(Page p) {
    if (p.busy) return;
    dialog()
        .setTitle("删除第 " + (book.pages.indexOf(p) + 1) + " 页？")
        .setMessage("该页的原图和处理结果会一起移除。")
        .setNegativeButton("取消", null)
        .setPositiveButton(
            "删除",
            (a, b) -> {
              book.pages.remove(p);
              Library.erase(p.dir);
              grid();
            })
        .show();
  }

  private void page(Page p) {
    setScene(VIEW);
    current = p;
    LinearLayout root = layout(true);
    root.setBackgroundColor(INK);
    LinearLayout h = header(root, "", this::grid);
    previewTitle = (TextView) h.getChildAt(1);
    add(
        h,
        pill(
            "转扫描",
            13,
            MINT,
            SOFT,
            () -> {
              if (p.ready()) convert(p);
              else toast("请等页面处理完成");
            }),
        W,
        35,
        0);
    add(h, icon("more", "移动或删除", () -> pageOptions(p)), 45, 45, 0);
    editor = new Editor(this, Quad.FULL, false);
    editor.setBackgroundColor(0xff050709);
    add(root, editor, F, 0, 1);
    LinearLayout nav = layout(false);
    add(root, nav, F, 48, 0);
    add(nav, icon("back", "上一页", () -> step(-1)), 52, 44, 0);
    previewSub = label("", 12, FAINT, false);
    add(nav, previewSub, 0, F, 1);
    add(nav, icon("next", "下一页", () -> step(1)), 52, 44, 0);
    LinearLayout tools = layout(false);
    tools.setPadding(d(12), 0, d(12), d(14));
    add(root, tools, F, 72, 0);
    String[] actions = {"裁剪", "调色", "旋转", "删除"};
    for (int i = 0; i < 4; i++) {
      final int index = i;
      add(
          tools,
          pill(
              actions[i],
              14,
              i == 3 ? 0xffffa9a9 : WHITE,
              SOFT,
              () -> {
                if (!p.ready()) {
                  toast("请等待处理完成");
                  return;
                }
                if (index == 0) trim(p);
                if (index == 1) {
                  int primary = Depth.extra(p.raw, 0).isFile() ? 5 : 4;
                  String[] names = Arrays.copyOf(Vision.MODES, primary + 3);
                  String[] notes = Arrays.copyOf(Vision.EXPLAIN, primary + 3);
                  System.arraycopy(ScanCopy.NAMES, 0, names, primary, 3);
                  System.arraycopy(ScanCopy.HELP, 0, notes, primary, 3);
                  choose(
                      "重新处理原图",
                      names,
                      notes,
                      p.mode >= 5 ? p.mode - 5 + primary : (p.mode < primary ? p.mode : -1),
                      k ->
                          redo(
                              p, p.q, p.screen, k < primary ? k : k - primary + 5, p.turns, false));
                }
                if (index == 2) redo(p, p.q, p.screen, p.mode, (p.turns + 1) % 4, false);
                if (index == 3) deletePage(p);
              }),
          0,
          43,
          1);
      if (i != 3) gap(tools, 6, 0);
    }
    present(root);
    loadCurrent();
  }

  private void step(int dir) {
    int index = book.pages.indexOf(current) + dir;
    if (index < 0 || index >= book.pages.size()) return;
    Page p = book.pages.get(index);
    if (p.ready()) page(p);
    else toast("本页尚未完成");
  }

  private void loadCurrent() {
    Page p = current;
    previewTitle.setText("第 " + (book.pages.indexOf(p) + 1) + " 页   /   " + book.pages.size());
    previewSub.setText(
        p.busy
            ? "正在从原图处理…"
            : !p.error.isEmpty()
                ? p.error
                : p.partial
                    ? "只拍到局部 · 缺失内容需补拍"
                    : p.review
                        ? "未确认四边，已保留全图 · 点裁剪调整"
                        : (p.mode == Vision.DEPTH
                                ? (p.layers > 0 ? "景深合成" : "单帧高清")
                                : ScanCopy.name(p.mode))
                            + "   ·   "
                            + p.w
                            + " × "
                            + p.h
                            + "   ·   双击放大");
    if (p.ready() && !loadedKey.equals(p.image().getPath())) {
      loadedKey = p.image().getPath();
      loadEditor(p.image(), 0);
    }
  }

  private void loadEditor(File file, int rotation) {
    int gen = generation;
    library.thumbs.execute(
        () -> {
          try {
            Bitmap b = decode(file, rotation == 0 ? 2550 : 1500, rotation);
            main.post(
                () -> {
                  if (gen == generation && editor != null) {
                    editor.zoom = 1;
                    editor.tx = editor.ty = 0;
                    editor.bitmap(b);
                    if (b == null) toast("图片无法显示");
                  }
                });
          } catch (OutOfMemoryError e) {
            main.post(() -> toast("内存不足，请稍后重试"));
          }
        });
  }

  private void redo(Page p, Quad q, boolean phone, int style, int turns, boolean auto) {
    library.submit(p, q, phone, style, turns, auto);
    loadedKey = "";
    if (scene != VIEW) page(p);
    else loadCurrent();
  }

  private void trim(Page p) {
    setScene(TRIM);
    LinearLayout root = layout(true);
    root.setBackgroundColor(INK);
    LinearLayout h = header(root, "调整四角", () -> page(p));
    final boolean[] ratio = {p.screen};
    final double[] shape = {p.ratio};
    add(
        h,
        pill(
            "应用",
            15,
            INK,
            MINT,
            () -> {
              p.ratio = shape[0];
              redo(p, editor.q, ratio[0], p.mode, p.turns, false);
            }),
        W,
        38,
        0);
    editor = new Editor(this, p.q == null ? Quad.FULL : p.q, true);
    add(root, editor, F, 0, 1);
    add(root, label("拖动四个角，将选框贴合要保留的区域", 13, FAINT, false), F, 36, 0);
    LinearLayout tools = layout(false);
    tools.setPadding(d(12), 0, d(12), d(16));
    add(root, tools, F, 78, 0);
    TextView ratioBtn = pill(Formats.label(ratio[0], shape[0], true), 12, MINT, SOFT, () -> {});
    click(
        ratioBtn,
        () ->
            chooseRatio(
                ratio[0],
                shape[0],
                (phone, aspect) -> {
                  ratio[0] = phone;
                  shape[0] = aspect;
                  ratioBtn.setText(Formats.label(phone, aspect, true));
                }));
    add(tools, ratioBtn, 0, 42, 1.16f);
    gap(tools, 7, 0);
    add(
        tools,
        pill(
            "全图",
            13,
            WHITE,
            SOFT,
            () -> {
              editor.q = Quad.FULL;
              editor.invalidate();
              ratio[0] = false;
              ratioBtn.setText("自由比例");
            }),
        0,
        42,
        .75f);
    gap(tools, 7, 0);
    add(
        tools,
        pill(
            "自动识别",
            13,
            WHITE,
            SOFT,
            () -> {
              int gen = generation;
              boolean phone = ratio[0];
              double target = shape[0];
              toast("正在寻找边缘");
              library.render.execute(
                  () -> {
                    org.opencv.core.Mat src =
                        org.opencv.imgcodecs.Imgcodecs.imread(
                            p.raw.getPath(),
                            org.opencv.imgcodecs.Imgcodecs.IMREAD_COLOR
                                | org.opencv.imgcodecs.Imgcodecs.IMREAD_IGNORE_ORIENTATION);
                    try {
                      Quad q = Vision.detect(src, p.rotation, phone, null, target);
                      main.post(
                          () -> {
                            if (gen == generation) {
                              if (q != null) {
                                editor.q = q;
                                editor.invalidate();
                              } else toast("未找到，请手动调整");
                            }
                          });
                    } catch (Exception e) {
                      main.post(() -> toast("识别失败"));
                    } finally {
                      src.release();
                    }
                  });
            }),
        0,
        42,
        1.08f);
    present(root);
    loadEditor(p.raw, p.rotation);
  }

  private void books() {
    if (!canLeave()) return;
    setScene(BOOKS);
    LinearLayout root = layout(true);
    root.setBackgroundColor(INK);
    LinearLayout head = header(root, "文档库", this::scan);
    add(
        head,
        pill(
            "＋ 新建",
            14,
            INK,
            MINT,
            () -> {
              if (!book.pages.isEmpty()) book = library.newBook();
              scan();
            }),
        W,
        38,
        0);
    ScrollView sv = new ScrollView(this);
    add(root, sv, F, 0, 1);
    LinearLayout list = layout(true);
    list.setPadding(d(13), d(12), d(13), d(20));
    sv.addView(list);
    File[] dirs = Library.dirs(library.base);
    for (int i = dirs.length - 1; i >= 0; i--) {
      File dir = dirs[i];
      boolean here = dir.equals(book.dir);
      File[] pages = Library.dirs(dir);
      if (!here && pages.length == 0) continue;
      LinearLayout row = layout(false);
      row.setBackground(bg(here ? 0xff183a32 : SOFT, 17));
      row.setPadding(d(12), d(11), d(4), d(11));
      add(list, row, F, 93, 0);
      gap(list, 0, 10);
      ImageView cover = new ImageView(this);
      cover.setBackground(bg(INK, 7));
      cover.setClipToOutline(true);
      cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
      add(row, cover, 50, 69, 0);
      if (pages.length > 0) loadThumb(cover, new Page(pages[0]).thumb());
      String title = Library.read(new File(dir, "title"), "扫描文档");
      gap(row, 13, 0);
      LinearLayout info = layout(true);
      add(row, info, 0, F, 1);
      TextView name = label(title, 15, WHITE, true);
      name.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
      add(info, name, F, 31, 0);
      TextView sub =
          label((here ? "当前文档   ·   " : "") + pages.length + " 页", 13, here ? MINT : FAINT, false);
      sub.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
      add(info, sub, F, 25, 0);
      add(
          row,
          icon(
              "more",
              "文档操作",
              () ->
                  choose(
                      title,
                      new String[] {"继续扫描", "重命名", "删除文档"},
                      null,
                      -1,
                      k -> {
                        if (k == 2) {
                          removeBook(dir, title);
                          return;
                        }
                        book = library.open(dir);
                        library.recover(book);
                        if (k == 0) scan();
                        else {
                          grid();
                          rename();
                        }
                      })),
          42,
          42,
          0);
      click(
          row,
          () -> {
            book = library.open(dir);
            library.recover(book);
            grid();
          });
    }
    add(root, label("仅保存在本机，卸载前请导出重要文档", 12, FAINT, false), F, 44, 0);
    present(root);
  }

  private void removeBook(File dir, String title) {
    if (library.queued.get() > 0) {
      toast("请等待处理完成");
      return;
    }
    dialog()
        .setTitle("删除文档？")
        .setMessage("将删除「" + title + "」及其本机原图，已经导出的 PDF 不受影响。")
        .setNegativeButton("取消", null)
        .setPositiveButton(
            "删除",
            (a, b) -> {
              if (dir.equals(book.dir)) book = library.newBook();
              library.remove(book, dir);
              books();
            })
        .show();
  }

  private PdfImport pendingPdf;

  private void importPhoto() {
    if (!canLeave()) return;
    pauseAuto();
    choose(
        "导入与转扫描",
        new String[] {"照片 · 自动找边", "图片 · 保留整张", "PDF 转扫描"},
        new String[] {"追加到当前文档，可多选。使用当前屏幕或纸张比例", "截图或已裁好的图片，不重新框选", "选择页码生成新文档，再预览和调整扫描效果"},
        -1,
        index -> {
          if (index < 2) {
            pickPhotos(index == 0 ? IMPORT : IMPORT_FLAT);
            return;
          }
          Intent intent =
              new Intent(Intent.ACTION_OPEN_DOCUMENT)
                  .setType("application/pdf")
                  .addCategory(Intent.CATEGORY_OPENABLE);
          try {
            startActivityForResult(intent, IMPORT_PDF);
          } catch (Exception ex) {
            toast("系统文件选择器不可用");
          }
        });
  }

  private void cancelProgress(String title) {
    exporting = true;
    cancelCopy.set(false);
    waitDialog =
        dialog()
            .setTitle(title)
            .setMessage("请稍候…")
            .setCancelable(false)
            .setNegativeButton("取消", null)
            .show();
    waitDialog
        .getButton(DialogInterface.BUTTON_NEGATIVE)
        .setOnClickListener(
            v -> {
              cancelCopy.set(true);
              v.setEnabled(false);
              waitDialog.setMessage("正在取消…");
            });
  }

  private void openPdfSource(Uri uri) {
    if (isFinishing() || isDestroyed()) return;
    grid();
    cancelProgress("打开 PDF");
    PdfImport source = new PdfImport(this);
    library.render.execute(
        () -> {
          try {
            int pages = source.open(uri, cancelCopy);
            main.post(
                () -> {
                  endProgress();
                  if (isDestroyed() || isFinishing() || cancelCopy.get()) {
                    library.render.execute(source::close);
                    return;
                  }
                  pdfPages(source, pages);
                });
          } catch (Exception | OutOfMemoryError e) {
            source.close();
            failPdf(e);
          }
        });
  }

  private void failPdf(Throwable e) {
    main.post(
        () -> {
          endProgress();
          if (isDestroyed() || isFinishing()) return;
          if (cancelCopy.get()) {
            toast("已取消，原文档未改动");
            return;
          }
          String note =
              e instanceof SecurityException
                  ? "无法读取加密或受保护的 PDF"
                  : e instanceof IOException
                          && e.getMessage() != null
                          && !e.getMessage().contains("/")
                      ? e.getMessage()
                      : "请检查文件和剩余存储空间";
          dialog().setTitle("PDF 导入失败").setMessage(note).setPositiveButton("关闭", null).show();
        });
  }

  private void pdfPages(PdfImport source, int count) {
    pendingPdf = source;
    LinearLayout list = layout(true);
    list.setPadding(d(20), d(8), d(20), 0);
    add(list, label("共 " + count + " 页，按原顺序导入", 14, WHITE, false), F, 32, 0);
    EditText range = new EditText(this);
    range.setHint("例如 1-3,5");
    range.setSingleLine(true);
    range.setText(count == 1 ? "1" : "1-" + count);
    range.setSelectAllOnFocus(true);
    add(list, range, F, 56, 0);
    TextView note = label("将另存为可调整的图片文档。转换后的 PDF 不保留原文件的文字层和链接。", 13, FAINT, false);
    note.setSingleLine(false);
    note.setGravity(Gravity.START);
    add(list, note, F, W, 0);
    AlertDialog dlg =
        dialog()
            .setTitle("选择 PDF 页码")
            .setView(list)
            .setNegativeButton("取消", null)
            .setPositiveButton("导入预览", null)
            .show();
    dlg.setOnDismissListener(x -> releasePdf());
    dlg.getButton(DialogInterface.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              BitSet picked;
              try {
                picked = ScanCopy.parse(range.getText().toString(), count);
              } catch (IllegalArgumentException e) {
                range.setError("页码或范围无效");
                return;
              }
              pendingPdf = null;
              dlg.dismiss();
              cancelProgress("导入 PDF");
              library.render.execute(
                  () -> {
                    try (source) {
                      File dir =
                          source.create(
                              library,
                              picked,
                              lowMemory,
                              cancelCopy,
                              n ->
                                  main.post(
                                      () -> {
                                        if (waitDialog != null && !cancelCopy.get())
                                          waitDialog.setMessage(
                                              "已导入 " + n + " / " + picked.cardinality() + " 页");
                                      }));
                      main.post(
                          () -> {
                            endProgress();
                            if (isDestroyed() || isFinishing()) return;
                            book = library.open(dir);
                            convert(null);
                          });
                    } catch (Exception | OutOfMemoryError ex) {
                      failPdf(ex);
                    }
                  });
            });
  }

  private void releasePdf() {
    PdfImport pdf = pendingPdf;
    pendingPdf = null;
    if (pdf != null) library.render.execute(pdf::close);
  }

  private void pickPhotos(int requestId) {
    if (!canLeave() || library.queued.get() >= 3) {
      toast("请等当前照片处理完成");
      return;
    }
    pauseAuto();
    Intent i =
        new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("image/*");
    i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"image/jpeg", "image/png", "image/webp"});
    i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
    try {
      startActivityForResult(i, requestId);
    } catch (Exception ex) {
      toast("系统文件选择器不可用");
    }
  }

  private void loadImport(ArrayList<Uri> uris, boolean autoFind) {
    grid();
    progress("读取图片", true);
    boolean phone = autoFind && screen && !smart;
    double capturedRatio = autoFind && smart ? Formats.SMART : targetRatio;
    final Book importTarget = book;
    int style = !autoFind ? Vision.ORIGINAL : mode == Vision.DEPTH ? Vision.HD : mode;
    library.io.execute(
        () -> {
          int errors = 0;
          for (Uri uri : uris) {
            try {
              while (library.queued.get() >= 3) Thread.sleep(60);
              if (importTarget.dir.getUsableSpace() < 70_000_000L) throw new IOException("空间不足");
              Page p = new Page(new File(importTarget.dir, Library.id()));
              try {
                File tmp = new File(p.dir, "incoming");
                try (InputStream in = getContentResolver().openInputStream(uri);
                    OutputStream out = new FileOutputStream(tmp)) {
                  byte[] b = new byte[65536];
                  int n;
                  long total = 0;
                  while ((n = in.read(b)) != -1) {
                    total += n;
                    if (total > 48000000L) throw new IOException("图片过大");
                    out.write(b, 0, n);
                  }
                }
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(tmp.getPath(), opts);
                if (opts.outWidth <= 0
                    || opts.outHeight <= 0
                    || ((long) opts.outWidth) * opts.outHeight > 24_000_000)
                  throw new IOException("分辨率不支持");
                int orient = 1;
                try {
                  orient =
                      new ExifInterface(tmp.getPath())
                          .getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
                } catch (Exception ignored) {
                }
                p.rotation = orient == 6 ? 90 : orient == 3 ? 180 : orient == 8 ? 270 : 0;
                p.screen = phone;
                p.ratio = capturedRatio;
                p.mode = style;
                p.automatic = autoFind;
                if (!autoFind) p.q = Quad.FULL;
                p.save();
                Library.move(tmp, p.raw);
                library.submit(p, p.q, phone, style, 0, autoFind);
                main.post(
                    () -> {
                      importTarget.pages.add(p);
                      if (!isDestroyed()) changed();
                    });
              } catch (Exception e) {
                Library.erase(p.dir);
                throw e;
              }
            } catch (Exception e) {
              Log.w(TAG, "import", e);
              errors++;
            }
          }
          int failed = errors;
          main.post(
              () -> {
                endProgress();
                if (isDestroyed() || isFinishing()) return;
                grid();
                if (failed > 0) toast(failed + " 张图片导入失败，支持 2400 万像素以内的常用图片");
              });
        });
  }

  private void progress(String note, boolean busy) {
    exporting = busy;
    waitDialog = dialog().setTitle(note).setMessage("请稍候…").setCancelable(false).show();
  }

  private void endProgress() {
    exporting = false;
    if (waitDialog != null && waitDialog.isShowing() && !isDestroyed()) waitDialog.dismiss();
    waitDialog = null;
  }

  private void export() {
    if (book.pages.isEmpty()) {
      toast("请先拍摄或导入图片");
      return;
    }
    try {
      exported = book.snapshot();
    } catch (IOException ex) {
      toast(ex.getMessage());
      return;
    }
    choose(
        "导出 " + exported.size() + " 页 PDF",
        new String[] {"原比例", "A4 纸张"},
        new String[] {"保留每页的长宽比，适合手机阅读", "白底居中，保留页边距，适合打印"},
        -1,
        i -> {
          pdfA4 = i == 1;
          if (Build.VERSION.SDK_INT >= 29)
            choose(
                "保存位置",
                new String[] {"本机下载目录", "选择其他位置"},
                new String[] {"下载 / 映页扫描", "通过系统文件选择器保存"},
                -1,
                where -> {
                  if (where == 0) savePdf(null);
                  else chooser();
                });
          else chooser();
        });
  }

  private String filename() {
    return book.name.replaceAll("[\\\\/:*?\"<>|]", "_") + ".pdf";
  }

  private void chooser() {
    Intent i =
        new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_TITLE, filename());
    try {
      startActivityForResult(i, SAVE);
    } catch (Exception e) {
      toast("系统文件选择器不可用");
    }
  }

  private void savePdf(Uri chosen) {
    if (exported == null)
      try {
        exported = book.snapshot();
      } catch (IOException e) {
        toast(e.getMessage());
        return;
      }
    ArrayList<PdfStream.Image> images = exported;
    progress("正在导出 PDF", true);
    String fn = filename();
    boolean a4 = pdfA4;
    library.io.execute(
        () -> {
          ContentResolver resolver = getContentResolver();
          Uri uri = chosen;
          try {
            if (uri == null && Build.VERSION.SDK_INT >= 29) {
              ContentValues v = new ContentValues();
              v.put(MediaStore.MediaColumns.DISPLAY_NAME, fn);
              v.put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
              v.put(MediaStore.MediaColumns.IS_PENDING, 1);
              v.put(
                  MediaStore.MediaColumns.RELATIVE_PATH,
                  Environment.DIRECTORY_DOWNLOADS + "/映页扫描/");
              uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            }
            if (uri == null) throw new IOException("无法创建文件");
            try (OutputStream out = resolver.openOutputStream(uri, "w")) {
              if (out == null) throw new IOException("无法写入");
              PdfStream.export(
                  out,
                  images,
                  a4,
                  n ->
                      main.post(
                          () -> {
                            if (waitDialog != null)
                              waitDialog.setMessage("已写入 " + n + " / " + images.size() + " 页");
                          }));
            }
            if (chosen == null) {
              ContentValues v = new ContentValues();
              v.put(MediaStore.MediaColumns.IS_PENDING, 0);
              resolver.update(uri, v, null, null);
            }
            Uri saved = uri;
            main.post(
                () -> {
                  endProgress();
                  if (isDestroyed() || isFinishing()) return;
                  dialog()
                      .setTitle("PDF 已保存")
                      .setMessage(
                          images.size()
                              + " 页   ·   "
                              + (a4 ? "A4 纸张" : "原比例")
                              + (chosen == null ? "\n下载 / 映页扫描" : "\n已保存到所选位置"))
                      .setPositiveButton("完成", null)
                      .setNeutralButton("打开", (d, i) -> openPdf(saved, false))
                      .setNegativeButton("分享", (d, i) -> openPdf(saved, true))
                      .show();
                });
          } catch (Exception e) {
            Log.e(TAG, "export failed", e);
            if (chosen == null && uri != null)
              try {
                resolver.delete(uri, null, null);
              } catch (Exception ignored) {
              }
            main.post(
                () -> {
                  endProgress();
                  toast("保存失败，请检查空间或选择其他位置");
                });
          }
        });
  }

  private void openPdf(Uri uri, boolean share) {
    Intent i = new Intent(share ? Intent.ACTION_SEND : Intent.ACTION_VIEW);
    if (share) i.setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri);
    else i.setDataAndType(uri, "application/pdf");
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    try {
      startActivity(share ? Intent.createChooser(i, "分享 PDF") : i);
    } catch (Exception e) {
      toast("未找到可以打开 PDF 的应用");
    }
  }

  @Override
  public void onActivityResult(int req, int result, Intent data) {
    super.onActivityResult(req, result, data);
    if (result != RESULT_OK || data == null) return;
    if (req == SAVE && data.getData() != null) savePdf(data.getData());
    if (req == IMPORT_PDF && data.getData() != null) openPdfSource(data.getData());
    if (req == IMPORT || req == IMPORT_FLAT) {
      ArrayList<Uri> uris = new ArrayList<>();
      if (data.getClipData() != null)
        for (int i = 0; i < data.getClipData().getItemCount(); i++)
          uris.add(data.getClipData().getItemAt(i).getUri());
      else if (data.getData() != null) uris.add(data.getData());
      if (!uris.isEmpty()) loadImport(uris, req == IMPORT);
    }
  }

  @Override
  public boolean onKeyDown(int key, KeyEvent event) {
    if (scene == SCAN
        && (key == KeyEvent.KEYCODE_VOLUME_DOWN || key == KeyEvent.KEYCODE_VOLUME_UP)) {
      if (event.getRepeatCount() == 0) shoot();
      return true;
    }
    return super.onKeyDown(key, event);
  }

  @Override
  public boolean onKeyUp(int key, KeyEvent event) {
    if (scene == SCAN && (key == KeyEvent.KEYCODE_VOLUME_DOWN || key == KeyEvent.KEYCODE_VOLUME_UP))
      return true;
    return super.onKeyUp(key, event);
  }

  @Override
  public void onBackPressed() {
    if (exporting) return;
    if (scene == TRIM) page(current);
    else if (scene == VIEW || scene == CONVERT) grid();
    else if (scene == GRID || scene == BOOKS) scan();
    else if (auto) toggleAuto();
    else if (canLeave()) super.onBackPressed();
  }
}
