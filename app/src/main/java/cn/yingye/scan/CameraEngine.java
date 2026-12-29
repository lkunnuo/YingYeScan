package cn.yingye.scan;

import static android.hardware.camera2.CaptureRequest.*;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.hardware.camera2.params.*;
import android.media.Image;
import android.media.ImageReader;
import android.os.*;
import android.util.*;
import android.view.Surface;
import android.view.WindowManager;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.imgproc.Imgproc;

final class CameraEngine {
  static final String TAG = "YingYe";

  interface Listener {
    void configured(CameraEngine source, double previewRatio, String description);

    void state(CameraEngine source, Quad q, String note, boolean ready, boolean locked);

    void failure(CameraEngine source, String message);

    void interrupted(CameraEngine source, String message);

    void image(CameraEngine source, byte[] data, Shot shot);

    boolean space();
  }

  static final class Shot {
    final Quad q;
    final int rot, mode;
    double ratio;
    final boolean phone, find, automatic;
    final long time = SystemClock.elapsedRealtime();
    final TurnGate.Sample sample;
    byte[] primary;
    final byte[][] extra = new byte[2][];
    float center, span;
    int stage;

    Shot(
        Quad q,
        int rot,
        int mode,
        boolean phone,
        boolean find,
        boolean automatic,
        TurnGate.Sample sample) {
      this.q = q;
      this.rot = rot;
      this.mode = mode;
      this.phone = phone;
      this.find = find;
      this.automatic = automatic;
      this.sample = sample;
    }
  }

  private final HandlerThread sensorThread = new HandlerThread("Yingye.Camera");
  private final HandlerThread visionThread = new HandlerThread("Yingye.Analysis", 3);
  private final Handler cam, analysis, ui = new Handler(Looper.getMainLooper());
  private final CameraManager manager;
  private final Listener listener;
  private final SurfaceTexture texture;
  private Surface output;
  private CameraCharacteristics chars;
  private CameraDevice device;
  private CameraCaptureSession session;
  private ImageReader yuv, jpeg;
  private CaptureRequest.Builder preview;
  private Rect active;
  private Range<Integer> isoRange, screenFps, paperFps;
  private int rotation = 90;
  private volatile boolean fullControls, manualFocus, compat, switchToYuv;
  private boolean hasAF, hasAE, canTrigger, flash, hasStarted;
  private final boolean lowMemory;
  private int attempt, afMode, bandMode;
  private final int displayDegrees;
  private volatile Shot requestYuv;
  private volatile double photoRatio = .75,
      previewRatio = .75,
      analysisRatio = .75,
      sensorRatio = .75;
  private Range<Long> exposureRange;
  private Mat downsized;
  private float evStep = 1f / 3, maxFocus;
  private Range<Integer> evRange;
  private MeteringRectangle[] focusBox;
  private volatile boolean closed, streaming, auto, phone, focusLock;
  private volatile int mode, delay, ev, shutter;
  volatile boolean checkOcclusion = true, allowPartial;
  private volatile boolean smart;
  private volatile double inferred;
  private volatile boolean reliable;
  private volatile int configId;
  private volatile double ratio = Quad.PHONE;
  private volatile Integer afState;
  private volatile Float focusValue;
  private Float hold, bracketFocus;
  private long lastPreview, firstPreview, frameTs;
  private int frames, frameCount;
  private volatile int lastIso = 150;
  private long lastAnalysisStats;
  private int analyzed, detected;
  private long workTime;
  private volatile long lastExposure = 8333333;
  private int iso = 150;
  private final AtomicBoolean busy = new AtomicBoolean();
  private Shot pending;
  private volatile long lastShot = -10000, focusAt = -10000, afHoldUntil;
  private volatile Quad locked, shown;
  private volatile TurnGate.Sample latest;
  private volatile long detectedAt;
  private ScreenFinder finder;
  private TurnGate gate;
  private Mat upright;
  private int missed;
  private long lastRun, lastMeterAt, nextDetailFocus;
  private double meterArea;
  private double meterX = .5, meterY = .5;
  private int meterEpoch;
  private long begin;

  CameraEngine(
      Context c,
      SurfaceTexture tex,
      Listener l,
      boolean screen,
      int mode,
      int delay,
      int ev,
      int shutter,
      boolean compatibility) {
    ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
    lowMemory = am.isLowRamDevice() || am.getMemoryClass() <= 128;
    compat = compatibility;
    displayDegrees =
        ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE))
                .getDefaultDisplay()
                .getRotation()
            * 90;
    manager = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
    texture = tex;
    listener = l;
    phone = screen;
    this.mode = mode;
    this.delay = delay;
    this.ev = ev;
    this.shutter = shutter;
    sensorThread.start();
    visionThread.start();
    cam = new Handler(sensorThread.getLooper());
    analysis = new Handler(visionThread.getLooper());
  }

  void start() {
    begin = SystemClock.elapsedRealtime();
    analysis.post(
        () -> {
          try {
            Vision.load();
            if (closed) return;
            finder = new ScreenFinder();
            gate = new TurnGate();
            upright = new Mat();
            downsized = new Mat();
          } catch (Throwable e) {
            problem("图像引擎初始化失败", e);
          }
        });
    cam.post(this::open);
  }

  private void problem(String message, Throwable e) {
    if (e != null) Log.e(TAG, message, e);
    else Log.w(TAG, message);
    if (!closed)
      ui.post(
          () -> {
            if (!closed) listener.failure(this, message);
          });
  }

  private void fault(String message) {
    if (closed) return;
    streaming = false;
    if (pending != null && !compat) switchToYuv = true;
    requestYuv = null;
    busy.set(false);
    pending = null;
    Log.w(TAG, message);
    ui.post(
        () -> {
          if (!closed) listener.interrupted(this, message);
        });
  }

  @SuppressLint("MissingPermission")
  private void open() {
    try {
      if (closed) return;
      String id = null;
      double best = Double.NEGATIVE_INFINITY;
      for (String option : manager.getCameraIdList()) {
        try {
          CameraCharacteristics c = manager.getCameraCharacteristics(option);
          double score = CameraProfile.rank(option, c);
          if (score > best) {
            best = score;
            id = option;
            chars = c;
          }
        } catch (CameraAccessException | IllegalArgumentException e) {
          Log.w(TAG, "skip camera", e);
        }
      }
      if (id == null) throw new IllegalStateException("找不到后置相机");
      Range<Integer>[] rates =
          chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
      if (rates != null)
        for (Range<Integer> rate : rates)
          if (rate.getUpper() == 30) {
            if (rate.getLower() == 30) screenFps = rate;
            if (paperFps == null || rate.getLower() < paperFps.getLower()) paperFps = rate;
          }
      Integer orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
      rotation = ((orientation == null ? 90 : orientation) - displayDegrees + 360) % 360;
      exposureRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
      int[] modes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
      afMode =
          CameraProfile.preferred(
              modes,
              CONTROL_AF_MODE_CONTINUOUS_PICTURE,
              CONTROL_AF_MODE_CONTINUOUS_VIDEO,
              CONTROL_AF_MODE_AUTO,
              CONTROL_AF_MODE_OFF);
      canTrigger = CameraProfile.has(modes, CONTROL_AF_MODE_AUTO);
      bandMode =
          CameraProfile.preferred(
              chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES),
              CONTROL_AE_ANTIBANDING_MODE_AUTO,
              CONTROL_AE_ANTIBANDING_MODE_50HZ,
              CONTROL_AE_ANTIBANDING_MODE_60HZ);
      flash = Boolean.TRUE.equals(chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
      active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
      evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
      Rational st = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
      if (st != null && st.floatValue() > 0) evStep = st.floatValue();
      Integer af = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF),
          ae = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE);
      hasAF = af != null && af > 0;
      hasAE = ae != null && ae > 0;
      isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
      Float mf = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
      maxFocus = mf == null ? 0 : mf;
      int[] caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
      if (caps != null)
        for (int c : caps)
          if (c == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
            fullControls = true;
      manualFocus = fullControls && maxFocus > 0 && CameraProfile.has(modes, CONTROL_AF_MODE_OFF);
      if (!speedSupported(shutter)) shutter = 0;
      manager.openCamera(
          id,
          new CameraDevice.StateCallback() {
            public void onOpened(CameraDevice c) {
              if (closed) {
                c.close();
                return;
              }
              device = c;
              configure();
            }

            public void onDisconnected(CameraDevice c) {
              c.close();
              fault("相机连接已中断");
            }

            public void onError(CameraDevice c, int code) {
              c.close();
              fault("相机暂不可用 (" + code + ")");
            }
          },
          cam);
    } catch (Exception e) {
      problem("无法打开后置相机，请检查相机权限", e);
    }
  }

  private void retryStreams(Throwable error) {
    if (closed) return;
    Log.w(TAG, "stream retry " + attempt, error);
    if (session != null) {
      session.close();
      session = null;
    }
    if (++attempt > 2) {
      fault("相机输出异常，请重试");
      return;
    }
    if (attempt == 2) compat = true;
    releaseStreams();
    configure();
  }

  private void configure() {
    if (closed || device == null) return;
    try {
      StreamConfigurationMap map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
      Size[] jpegs = map.getOutputSizes(ImageFormat.JPEG);
      if (jpegs == null || jpegs.length == 0) compat = true;
      boolean small = lowMemory || attempt > 0;
      Size high =
          compat
              ? null
              : CameraProfile.choose(
                  jpegs, small ? 3264 : 4000, 4. / 3, small ? 8_500_000L : 13_500_000L);
      if (high != null && (long) high.getWidth() * high.getHeight() > 21_000_000L) {
        compat = true;
        high = null;
      }
      double desired = high != null ? CameraProfile.aspect(high, 0) : 4. / 3;
      boolean legacy =
          Objects.equals(
              chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL),
              CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY);
      Size pv =
          CameraProfile.choose(
              map.getOutputSizes(SurfaceTexture.class), small ? 960 : 1280, desired, 2_074_000);
      int target = compat ? (small || legacy ? 1280 : 1920) : 640;
      Size low =
          CameraProfile.choose(
              map.getOutputSizes(ImageFormat.YUV_420_888),
              target,
              CameraProfile.aspect(pv, 0),
              compat ? 3_200_000 : 1_260_000);
      previewRatio = CameraProfile.aspect(pv, rotation);
      analysisRatio = CameraProfile.aspect(low, rotation);
      photoRatio = CameraProfile.aspect(compat ? low : high, rotation);
      sensorRatio =
          active == null
              ? photoRatio
              : CameraProfile.aspect(new Size(active.width(), active.height()), rotation);
      texture.setDefaultBufferSize(pv.getWidth(), pv.getHeight());
      output = new Surface(texture);
      yuv = ImageReader.newInstance(low.getWidth(), low.getHeight(), ImageFormat.YUV_420_888, 3);
      yuv.setOnImageAvailableListener(this::onFrame, analysis);
      List<Surface> surfaces = new ArrayList<>(Arrays.asList(output, yuv.getSurface()));
      if (!compat) {
        jpeg = ImageReader.newInstance(high.getWidth(), high.getHeight(), ImageFormat.JPEG, 2);
        jpeg.setOnImageAvailableListener(this::onJpeg, cam);
        surfaces.add(jpeg.getSurface());
      }
      preview = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
      preview.addTarget(output);
      preview.addTarget(yuv.getSurface());
      String summary = (compat ? "兼容拍照" : "相机直出") + " · " + (compat ? low : high);
      Log.i(
          TAG,
          "streams "
              + pv
              + " / "
              + low
              + " / "
              + high
              + " rotation="
              + rotation
              + " manual="
              + fullControls
              + " compat="
              + compat
              + " af="
              + afMode);
      device.createCaptureSession(
          surfaces,
          new CameraCaptureSession.StateCallback() {
            public void onConfigured(CameraCaptureSession s) {
              if (closed) {
                s.close();
                return;
              }
              session = s;
              try {
                apply(preview);
                session.setRepeatingRequest(preview.build(), data, cam);
                streaming = true;
                ui.post(
                    () -> {
                      if (!closed) listener.configured(CameraEngine.this, previewRatio, summary);
                    });
              } catch (Exception e) {
                retryStreams(e);
              }
            }

            public void onConfigureFailed(CameraCaptureSession s) {
              s.close();
              retryStreams(null);
            }
          },
          cam);
    } catch (Exception e) {
      retryStreams(e);
    }
  }

  boolean fallbackNeeded() {
    return switchToYuv;
  }

  boolean compatible() {
    return compat;
  }

  boolean lockAvailable() {
    return manualFocus;
  }

  boolean depthAvailable() {
    return manualFocus && !compat && !lowMemory;
  }

  boolean speedSupported(int speed) {
    return speed == 0
        || (fullControls
            && isoRange != null
            && exposureRange != null
            && exposureRange.contains(1_000_000_000L / speed));
  }

  boolean exposureAvailable() {
    return evRange != null && !evRange.getLower().equals(evRange.getUpper());
  }

  private final CameraCaptureSession.CaptureCallback data =
      new CameraCaptureSession.CaptureCallback() {
        @Override
        public void onCaptureCompleted(
            CameraCaptureSession s, CaptureRequest req, TotalCaptureResult result) {
          if (closed) return;
          afState = result.get(CaptureResult.CONTROL_AF_STATE);
          focusValue = result.get(CaptureResult.LENS_FOCUS_DISTANCE);
          Integer sensitivity = result.get(CaptureResult.SENSOR_SENSITIVITY);
          Long exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
          if (sensitivity != null) lastIso = sensitivity;
          if (exposure != null) lastExposure = exposure;
          long now = SystemClock.elapsedRealtime();
          if (firstPreview == 0) {
            firstPreview = now;
            frameTs = now;
            hasStarted = true;
            Log.i(TAG, "preview started ms=" + (now - begin));
          }
          frameCount++;
          frames++;
          if (now - frameTs >= 5000) {
            Log.i(
                TAG,
                "preview fps="
                    + (int) (frames * 10000L / (now - frameTs)) / 10.0
                    + " af="
                    + afState
                    + " lens="
                    + focusValue
                    + " exposure="
                    + lastExposure
                    + " iso="
                    + lastIso);
            frames = 0;
            frameTs = now;
          }
          lastPreview = now;
        }
      };

  private void apply(CaptureRequest.Builder b) {
    b.set(CONTROL_MODE, CONTROL_MODE_AUTO);
    if (flash) b.set(FLASH_MODE, FLASH_MODE_OFF);
    if (bandMode >= 0) b.set(CONTROL_AE_ANTIBANDING_MODE, bandMode);
    if (canTrigger) b.set(CONTROL_AF_TRIGGER, CONTROL_AF_TRIGGER_IDLE);
    Float focus = bracketFocus != null ? bracketFocus : hold;
    if (focus != null && manualFocus) {
      b.set(CONTROL_AF_MODE, CONTROL_AF_MODE_OFF);
      b.set(LENS_FOCUS_DISTANCE, focus);
    } else if (afMode >= 0) b.set(CONTROL_AF_MODE, afMode);
    if (focusBox != null) {
      if (hasAF) b.set(CONTROL_AF_REGIONS, focusBox);
      if (hasAE) b.set(CONTROL_AE_REGIONS, focusBox);
    }
    if (shutter > 0 && speedSupported(shutter)) {
      b.set(CONTROL_AE_MODE, CONTROL_AE_MODE_OFF);
      b.set(SENSOR_EXPOSURE_TIME, 1_000_000_000L / shutter);
      b.set(SENSOR_FRAME_DURATION, 33333333L);
      b.set(SENSOR_SENSITIVITY, isoRange.clamp(iso));
    } else {
      b.set(CONTROL_AE_MODE, CONTROL_AE_MODE_ON);
      Range<Integer> rate = phone && screenFps != null ? screenFps : paperFps;
      if (rate != null) b.set(CONTROL_AE_TARGET_FPS_RANGE, rate);
      if (evRange != null)
        b.set(CONTROL_AE_EXPOSURE_COMPENSATION, evRange.clamp(Math.round(ev / (6f * evStep))));
    }
  }

  private void repeat() {
    if (closed || session == null) return;
    try {
      apply(preview);
      session.setRepeatingRequest(preview.build(), data, cam);
    } catch (Exception e) {
      problem("相机参数未生效", e);
    }
  }

  void settings(int style, int wait, int exposure, int speed) {
    mode = style;
    delay = wait;
    cam.post(
        () -> {
          if (speed > 0 && (speed != shutter || exposure != ev)) {
            iso =
                (int)
                    Math.max(
                        1,
                        Math.min(
                            12000,
                            lastIso
                                * lastExposure
                                / 1e9
                                * speed
                                * Math.pow(2, (exposure - ev) / 6.)));
          }
          shutter = speedSupported(speed) ? speed : 0;
          ev = exposure;
          repeat();
        });
  }

  void screen(boolean value, double shape, boolean adaptive) {
    smart = adaptive;
    inferred = 0;
    reliable = false;
    ratio = shape;
    phone = value;
    locked = null;
    shown = null;
    latest = null;
    configId++;
    analysis.post(
        () -> {
          if (gate != null) gate.clear();
        });
    cam.post(this::repeat);
  }

  void automatic(boolean value) {
    auto = value;
    analysis.post(
        () -> {
          if (gate != null) gate.reset();
        });
  }

  boolean locked() {
    return locked != null;
  }

  void fixed(Quad q) {
    reliable = false;
    // A manual lock must never inherit an off-sensor warp.
    if (q != null && q.projection != null) q = new Quad(q.p);
    locked = CameraProfile.map(q, previewRatio, analysisRatio, sensorRatio);
    if (smart) inferred = Formats.infer(locked, analysisRatio, 1);
    configId++;
    analysis.post(
        () -> {
          if (gate != null) gate.reset();
        });
  }

  void freezeFocus(boolean enabled) {
    cam.post(
        () -> {
          if (enabled && (focusValue == null || !manualFocus)) {
            problem("请先对焦，再锁定焦距", null);
            return;
          }
          hold = enabled ? Math.max(0f, Math.min(maxFocus, focusValue)) : null;
          focusLock = enabled;
          meterEpoch++;
          repeat();
        });
  }

  boolean frozen() {
    return focusLock;
  }

  void touch(double u, double v) {
    cam.post(() -> meter(u, v, true));
  }

  private void meter(double u, double v, boolean trigger) {
    if (closed || session == null || active == null || bracketFocus != null) return;
    u = .5 + (u - .5) * Math.min(1, previewRatio / sensorRatio);
    v = .5 + (v - .5) * Math.min(1, sensorRatio / previewRatio);
    double a = rotation == 90 ? v : rotation == 270 ? 1 - v : rotation == 180 ? 1 - u : u;
    double b = rotation == 90 ? 1 - u : rotation == 270 ? u : rotation == 180 ? 1 - v : v;
    int r = Math.min(active.width(), active.height()) / (trigger ? 13 : 8);
    int x = active.left + Math.min(active.width() - r, Math.max(r, (int) (a * active.width())));
    int y = active.top + Math.min(active.height() - r, Math.max(r, (int) (b * active.height())));
    focusBox = new MeteringRectangle[] {new MeteringRectangle(x - r, y - r, 2 * r, 2 * r, 950)};
    focusAt = SystemClock.elapsedRealtime();
    if (trigger || afMode == CONTROL_AF_MODE_AUTO) {
      if (!canTrigger) {
        repeat();
        return;
      }
      hold = null;
      focusLock = false;
      afHoldUntil = focusAt + 3500;
      int epoch = ++meterEpoch;
      try {
        apply(preview);
        preview.set(CONTROL_AF_TRIGGER, CONTROL_AF_TRIGGER_CANCEL);
        session.capture(preview.build(), data, cam);
        preview.set(CONTROL_AF_MODE, CONTROL_AF_MODE_AUTO);
        preview.set(CONTROL_AF_TRIGGER, CONTROL_AF_TRIGGER_START);
        session.capture(preview.build(), data, cam);
        preview.set(CONTROL_AF_TRIGGER, CONTROL_AF_TRIGGER_IDLE);
        session.setRepeatingRequest(preview.build(), data, cam);
        cam.postDelayed(
            () -> {
              if (epoch == meterEpoch) repeat();
            },
            2600);
      } catch (Exception e) {
        repeat();
      }
    } else repeat();
  }

  // Shift the AF window toward the more distant (foreshortened) side.
  static double[] aim(Quad q, double aspect, int region) {
    double top = q.length(0, aspect, 1),
        right = q.length(1, aspect, 1),
        bottom = q.length(2, aspect, 1),
        left = q.length(3, aspect, 1);
    double u = .5 + Math.max(-.155, Math.min(.155, .53 * Math.log(left / right)));
    double v = .5 + Math.max(-.155, Math.min(.155, .53 * Math.log(top / bottom)));
    if (region == 0 || region == 2) v = region == 0 ? .25 : .75;
    if (region == 3 || region == 5) u = region == 3 ? .25 : .75;
    double[] a = new double[2];
    double[] weight = {(1 - u) * (1 - v), u * (1 - v), u * v, (1 - u) * v};
    for (int i = 0; i < 4; i++) {
      a[0] += weight[i] * q.x(i);
      a[1] += weight[i] * q.y(i);
    }
    return a;
  }

  private void send(Quad q, String note, boolean ready, int config) {
    boolean fixed = locked != null;
    ui.post(
        () -> {
          if (!closed && config == configId)
            listener.state(
                this,
                CameraProfile.map(q, analysisRatio, previewRatio, sensorRatio),
                note,
                ready,
                fixed);
        });
  }

  private void onFrame(ImageReader r) {
    try (Image frame = r.acquireLatestImage()) {
      long now = SystemClock.elapsedRealtime();
      if (closed || frame == null || finder == null || r != yuv) return;
      Shot yuvShot = requestYuv;
      if (yuvShot != null) {
        requestYuv = null;
        try {
          byte[] encoded = CameraProfile.encode(frame, yuvShot.mode == Vision.FAST ? 91 : 97);
          cam.post(
              () -> {
                if (pending == yuvShot) {
                  yuvShot.primary = encoded;
                  finishShot(yuvShot);
                }
              });
        } catch (Exception | OutOfMemoryError e) {
          cam.post(
              () -> {
                if (pending == yuvShot) failed("兼容拍摄失败，请重试", e);
              });
        }
        return;
      }
      if (now - lastRun < (lowMemory ? 136 : locked != null ? 80 : 97)) return;
      lastRun = now;
      Image.Plane y = frame.getPlanes()[0];
      Mat sensor =
          new Mat(
              frame.getHeight(), frame.getWidth(), CvType.CV_8UC1, y.getBuffer(), y.getRowStride());
      try {
        if (Math.max(sensor.cols(), sensor.rows()) > 800) {
          double factor = 640. / Math.max(sensor.cols(), sensor.rows());
          Imgproc.resize(
              sensor, downsized, new org.opencv.core.Size(), factor, factor, Imgproc.INTER_AREA);
          Vision.upright(downsized, upright, rotation);
        } else Vision.upright(sensor, upright, rotation);
      } finally {
        sensor.release();
      }
      int config = configId;
      Quad fixed = locked;
      Quad q =
          fixed != null
              ? fixed
              : finder.track(upright, phone && !smart, shown, smart ? Formats.SMART : ratio);
      if (config != configId) return;
      boolean partial = fixed == null && finder.visibleOnly();
      boolean complete = fixed != null || finder.complete(q) || (partial && allowPartial);
      analyzed++;
      if (q != null) detected++;
      workTime += SystemClock.elapsedRealtime() - now;
      if (lastAnalysisStats == 0) lastAnalysisStats = now;
      if (now - lastAnalysisStats > 10000) {
        Log.i(
            TAG,
            "analysis samples="
                + analyzed
                + " detected="
                + detected
                + " avgFindMs="
                + workTime / Math.max(1, analyzed));
        analyzed = detected = 0;
        workTime = 0;
        lastAnalysisStats = now;
      }
      boolean clipped =
          complete
              && (!CameraProfile.fits(q, analysisRatio, photoRatio, sensorRatio)
                  || !CameraProfile.fits(q, analysisRatio, previewRatio, sensorRatio));
      if (q == null || !complete || clipped) {
        reliable = false;
        missed++;
        gate.missed(upright, now);
        if (missed >= 3) {
          shown = null;
          latest = null;
        }
        if (partial) {
          shown = null;
          latest = null;
          inferred = 0;
        }
        send(
            q != null ? q : shown,
            partial && !allowPartial
                ? (finder.closeUp() ? "距离过近，请后退拍全屏" : "屏幕没拍全，请留出边距")
                : clipped
                    ? "请稍微退后，让四边都能拍全"
                    : smart ? "请让四边入镜，或点锁框手动调整" : phone ? "寻找完整屏幕，可点锁框手调" : "让纸张四边完整入镜",
            false,
            config);
        return;
      }
      if (fixed == null && q.diff(shown) < .024)
        q = shown.blend(q, q.diff(shown) < .006 ? .19 : .63);
      if (partial && smart) inferred = 0;
      else if (smart && (inferred == 0 || q.diff(shown) > .04))
        inferred = Formats.infer(q, upright.cols(), upright.rows());
      shown = q;
      reliable = true;
      missed = 0;
      detectedAt = now;
      if (!busy.get()
          && !focusLock
          && now > afHoldUntil
          && now - lastMeterAt > 1500
          && (lastMeterAt == 0
              || Math.hypot(q.cx() - meterX, q.cy() - meterY) > .096
              || q.area() > 1.32 * meterArea
              || q.area() < .76 * meterArea)) {
        lastMeterAt = now;
        meterX = q.cx();
        meterY = q.cy();
        meterArea = q.area();
        Quad previewQ = CameraProfile.map(q, analysisRatio, previewRatio, sensorRatio);
        double[] focusPoint = aim(previewQ, previewRatio, -1);
        double u = focusPoint[0], v = focusPoint[1];
        cam.post(
            () -> {
              if (config == configId && !focusLock && !busy.get() && now > afHoldUntil)
                meter(u, v, false);
            });
      }
      TurnGate.Sample sample = gate.read(upright, q);
      if (config != configId) return;
      latest = sample;
      Integer af = afState;
      boolean focusing =
          !focusLock
              && (now - focusAt < 280
                  || af != null
                      && (af == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN
                          || af == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN));
      boolean dim = sample.dark();
      gate.checkOcclusion = auto && checkOcclusion;
      int state = gate.update(sample, q, now, focusing, delay);
      // A sharp near edge can hide defocus at the far end. Offer one extra
      // metering attempt, while respecting touch focus and manual locks.
      if (auto
          && state == TurnGate.READY
          && !dim
          && !focusLock
          && hasAF
          && canTrigger
          && !busy.get()
          && mode != Vision.FAST
          && now > afHoldUntil
          && now >= nextDetailFocus) {
        int region = gate.softRegion(sample);
        if (region >= 0) {
          nextDetailFocus = now + 5500;
          Quad previewQ = CameraProfile.map(q, analysisRatio, previewRatio, sensorRatio);
          double[] point = aim(previewQ, previewRatio, region);
          cam.post(
              () -> {
                if (config == configId && auto && !focusLock && !busy.get() && now > afHoldUntil)
                  meter(point[0], point[1], true);
              });
          gate.reset();
          send(q, "正在对焦", false, config);
          return;
        }
      }
      String note;
      if (busy.get()) note = mode == Vision.DEPTH ? "景深拍摄中，请勿移动" : "正在拍摄";
      else if (auto && !listener.space()) note = "后台处理中，请稍候";
      else if (dim) note = "画面太暗，请提高屏幕亮度";
      else if (focusing) note = "正在对焦";
      else if (state == TurnGate.SAME && auto) note = "已拍摄，翻页继续";
      else if (state == TurnGate.BLOCKED && auto) note = "边缘可能受挡，可手动拍摄";
      else if (state == TurnGate.REALIGN) note = "选框变化，请保持稳定";
      else if (state == TurnGate.BLUR) note = "点按文字重新对焦";
      else if (state == TurnGate.READY || state == TurnGate.SAME)
        note = auto ? "保持稳定" : focusLock ? "焦距已锁定，可拍摄" : "已就绪，按快门拍摄";
      else note = auto ? "请保持稳定" : smart ? (inferred > 0 ? "已找到手机屏幕" : "已找到文档边缘") : "已找到边缘";
      if (partial
          && !busy.get()
          && !dim
          && !focusing
          && (state == TurnGate.READY || state == TurnGate.WAIT || state == TurnGate.MOVING))
        note = auto ? "局部连拍 · 只保存可见区域" : "仅拍到局部，后退可拍全屏";
      if (auto
          && state == TurnGate.READY
          && !dim
          && now - lastShot >= 820
          && listener.space()
          && !busy.get()) {
        if (capture(true)) note = "正在拍摄";
      }
      send(
          q,
          note,
          !dim && !focusing && (state == TurnGate.READY || state == TurnGate.SAME),
          config);
    } catch (IllegalStateException e) {
      if (!closed) Log.w(TAG, "reader", e);
    } catch (Exception e) {
      if (!closed) {
        Log.e(TAG, "analysis", e);
        send(null, "识别中断，可手动拍摄", false, configId);
      }
    }
  }

  boolean capture(boolean fromAuto) {
    if (closed
        || !streaming
        || (fromAuto && !auto)
        || !listener.space()
        || !busy.compareAndSet(false, true)) return false;
    long now = SystemClock.elapsedRealtime();
    Quad fixed = locked;
    Quad q = fixed != null ? fixed : reliable && now - detectedAt < 320 ? shown : null;
    if (fromAuto && q == null) {
      busy.set(false);
      return false;
    }
    double guessed = smart && q != null ? inferred : 0;
    Shot shot =
        new Shot(
            CameraProfile.map(q, analysisRatio, photoRatio, sensorRatio),
            rotation,
            mode == Vision.DEPTH && !depthAvailable() ? Vision.HD : mode,
            smart ? guessed > 0 : phone,
            fixed == null,
            fromAuto,
            latest);
    shot.ratio = guessed > 0 ? guessed : smart && fixed == null ? Formats.SMART : ratio;
    lastShot = now;
    cam.post(
        () -> {
          if (closed || session == null) {
            busy.set(false);
            return;
          }
          pending = shot;
          if (shot.mode == Vision.DEPTH
              && q != null
              && maxFocus > 0
              && fullControls
              && focusValue != null
              && focusValue > .4) {
            shot.center = focusValue;
            double a = q.length(0, 3, 4),
                b = q.length(1, 3, 4),
                c = q.length(2, 3, 4),
                d = q.length(3, 3, 4);
            double tilt = Math.hypot((a - c) / (a + c), (b - d) / (b + d));
            shot.span = (float) Math.min(1.45, Math.max(.38, shot.center * tilt * .84));
            Log.i(TAG, "depth center=" + shot.center + " spread=" + shot.span);
          }
          take(shot);
        });
    return true;
  }

  private void take(Shot shot) {
    if (closed || pending != shot || session == null) return;
    if (compat) {
      requestYuv = shot;
      cam.postDelayed(
          () -> {
            if (pending == shot) {
              requestYuv = null;
              failed("取景超时，请重拍", null);
            }
          },
          2800);
      return;
    }
    int stage = shot.stage;
    try {
      CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
      b.addTarget(jpeg.getSurface());
      apply(b);
      b.set(JPEG_ORIENTATION, 0);
      b.set(JPEG_QUALITY, (byte) (shot.mode == Vision.FAST ? 91 : 97));
      session.capture(
          b.build(),
          new CameraCaptureSession.CaptureCallback() {
            @Override
            public void onCaptureFailed(
                CameraCaptureSession s, CaptureRequest r, CaptureFailure f) {
              if (pending == shot && shot.stage == stage) failed("本页拍摄失败，请重拍", null);
            }
          },
          cam);
      cam.postDelayed(
          () -> {
            if (pending == shot && shot.stage == stage) failed("拍照超时，请重新拍摄", null);
          },
          4300);
    } catch (Exception e) {
      failed("未能拍摄，请重试", e);
    }
  }

  private void failed(String s, Throwable t) {
    if (pending != null && pending.primary != null) {
      finishShot(pending);
      return;
    }
    if (!compat && pending != null) {
      switchToYuv = true;
      fault("拍摄失败，切换兼容模式");
      return;
    }
    pending = null;
    busy.set(false);
    problem(s, t);
  }

  private void finishShot(Shot shot) {
    if (pending != shot) return;
    pending = null;
    if (bracketFocus != null) {
      bracketFocus = null;
      repeat();
    }
    long completed = SystemClock.elapsedRealtime();
    Log.i(
        TAG,
        "shot ms="
            + (completed - shot.time)
            + " frames="
            + (1 + shot.stage)
            + " auto="
            + shot.automatic);
    analysis.post(
        () -> {
          if (gate != null) {
            gate.last = shot.sample;
            gate.reset();
          }
        });
    ui.post(
        () -> {
          busy.set(false);
          listener.image(this, shot.primary, shot);
          shot.primary = null;
        });
  }

  private void waitForLens(Shot shot, long started) {
    if (pending != shot || closed) return;
    long t = SystemClock.elapsedRealtime() - started;
    if (t >= 470
        || (t > 155
            && focusValue != null
            && bracketFocus != null
            && Math.abs(focusValue - bracketFocus) < .16f)) {
      take(shot);
    } else cam.postDelayed(() -> waitForLens(shot, started), 40);
  }

  private void onJpeg(ImageReader r) {
    try (Image image = r.acquireNextImage()) {
      Shot shot = pending;
      if (shot == null || image == null) return;
      ByteBuffer b = image.getPlanes()[0].getBuffer();
      byte[] raw = new byte[b.remaining()];
      b.get(raw);
      if (shot.stage == 0) shot.primary = raw;
      else shot.extra[shot.stage - 1] = raw;
      if (shot.stage < 2 && shot.span > 0 && !closed) {
        shot.stage++;
        bracketFocus =
            Math.max(
                .1f, Math.min(maxFocus, shot.center + (shot.stage == 1 ? -shot.span : shot.span)));
        repeat();
        long since = SystemClock.elapsedRealtime();
        cam.postDelayed(() -> waitForLens(shot, since), 160);
      } else finishShot(shot);
    } catch (Exception e) {
      failed("图片接收失败", e);
    }
  }

  boolean shooting() {
    return busy.get();
  }

  private void releaseStreams() {
    if (output != null) {
      output.release();
      output = null;
    }
    if (jpeg != null) {
      jpeg.close();
      jpeg = null;
    }
    if (yuv != null) {
      yuv.close();
      yuv = null;
    }
  }

  void close() {
    if (closed) return;
    closed = true;
    auto = false;
    streaming = false;
    cam.post(
        () -> {
          if (pending != null && pending.primary != null) finishShot(pending);
          requestYuv = null;
          if (session != null) {
            session.close();
            session = null;
          }
          if (device != null) {
            device.close();
            device = null;
          }
          if (yuv != null) yuv.setOnImageAvailableListener(null, null);
          analysis.post(
              () -> {
                if (finder != null) finder.close();
                if (gate != null) gate.close();
                if (upright != null) upright.release();
                if (downsized != null) downsized.release();
                releaseStreams();
                visionThread.quitSafely();
              });
          cam.postDelayed(sensorThread::quitSafely, 500);
        });
  }
}
