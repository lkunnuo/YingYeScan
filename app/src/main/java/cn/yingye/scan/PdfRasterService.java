package cn.yingye.scan;

import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.*;
import java.io.*;

/**
 * PDF parsing runs under a separate, isolated uid. The main app passes a read-only descriptor for
 * the selected PDF and a fresh output descriptor per page. Neither document paths nor the app's
 * document store are shared with the renderer.
 */
public final class PdfRasterService extends Service {
  static final String TOKEN = "cn.yingye.scan.PdfRaster";
  static final int OPEN = IBinder.FIRST_CALL_TRANSACTION, PAGE = OPEN + 1, CLOSE = OPEN + 2;
  private PdfRenderer pdf;

  private synchronized void closePdf() {
    if (pdf != null) {
      pdf.close();
      pdf = null;
    }
  }

  private synchronized int handle(int op, Parcel in) throws IOException {
    if (op == CLOSE) {
      closePdf();
      return 0;
    }
    ParcelFileDescriptor fd = ParcelFileDescriptor.CREATOR.createFromParcel(in);
    if (op == OPEN) {
      closePdf();
      try {
        pdf = new PdfRenderer(fd);
      } catch (Exception e) {
        fd.close();
        throw e;
      }
      return pdf.getPageCount();
    }
    try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
      if (pdf == null) throw new IOException("未打开文件");
      int index = in.readInt(), maxSide = in.readInt();
      try (PdfRenderer.Page page = pdf.openPage(index)) {
        int w = page.getWidth(), h = page.getHeight();
        if (w < 1 || h < 1 || Math.max(w, h) > 50. * Math.min(w, h))
          throw new IOException("不支持的页面尺寸");
        double scale = Math.min(maxSide / (double) Math.max(w, h), Math.sqrt(7_200_000. / w / h));
        int width = (int) Math.round(w * scale), height = (int) Math.round(h * scale);
        Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
          image.eraseColor(Color.WHITE);
          page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
          if (!image.compress(Bitmap.CompressFormat.JPEG, 97, out)) throw new IOException("无法生成图像");
          return 1;
        } finally {
          image.recycle();
        }
      }
    }
  }

  private final Binder binder =
      new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
          if (code < OPEN || code > CLOSE || reply == null)
            return super.onTransact(code, data, reply, flags);
          data.enforceInterface(TOKEN);
          try {
            int result = handle(code, data);
            reply.writeNoException();
            reply.writeInt(result);
          } catch (SecurityException ex) {
            reply.writeException(new SecurityException("无法读取加密或受保护的 PDF"));
          } catch (Exception | OutOfMemoryError ex) {
            reply.writeException(new IllegalStateException("无法解析 PDF 页面"));
          }
          return true;
        }
      };

  @Override
  public IBinder onBind(Intent intent) {
    return binder;
  }

  @Override
  public void onDestroy() {
    closePdf();
    super.onDestroy();
  }
}
