package cn.yingye.scan;

import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.nio.file.*;
import java.util.BitSet;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One PDF per binding. All file work and calls to the renderer happen on the render worker. */
final class PdfImport implements AutoCloseable {
  private final Context context;
  private final CountDownLatch connected = new CountDownLatch(1);
  private volatile IBinder service;
  private boolean bound;
  private File input;
  private final ServiceConnection connection =
      new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder binder) {
          service = binder;
          connected.countDown();
        }

        public void onServiceDisconnected(ComponentName name) {
          service = null;
          connected.countDown();
        }

        public void onBindingDied(ComponentName name) {
          service = null;
          connected.countDown();
        }

        public void onNullBinding(ComponentName name) {
          service = null;
          connected.countDown();
        }
      };

  PdfImport(Context app) {
    context = app.getApplicationContext();
  }

  private int call(int op, ParcelFileDescriptor file, int index, int size) throws IOException {
    IBinder target = service;
    if (target == null) throw new IOException("PDF 读取服务暂不可用");
    Parcel data = Parcel.obtain(), reply = Parcel.obtain();
    try {
      data.writeInterfaceToken(PdfRasterService.TOKEN);
      if (file != null) file.writeToParcel(data, 0);
      data.writeInt(index);
      data.writeInt(size);
      if (!target.transact(op, data, reply, 0)) throw new IOException("PDF 读取服务不可用");
      reply.readException();
      return reply.readInt();
    } catch (RemoteException | IllegalStateException e) {
      throw new IOException("无法读取 PDF，请检查文件是否完整", e);
    } finally {
      data.recycle();
      reply.recycle();
    }
  }

  int open(Uri uri, AtomicBoolean stop) throws IOException {
    // Some document providers return pipes. PdfRenderer requires a seekable file.
    input = File.createTempFile("pdf-source-", ".tmp", context.getCacheDir());
    try (InputStream src = context.getContentResolver().openInputStream(uri);
        FileOutputStream dst = new FileOutputStream(input)) {
      if (src == null) throw new IOException("未能读取 PDF");
      byte[] block = new byte[65536];
      long available = input.getUsableSpace() - 64_000_000, bytes = 0;
      for (int n; (n = src.read(block)) >= 0; ) {
        if (stop.get()) throw new InterruptedIOException();
        bytes += n;
        if (bytes > available) throw new IOException("可用空间不足");
        dst.write(block, 0, n);
      }
    }
    bound =
        context.bindService(
            new Intent(context, PdfRasterService.class), connection, Context.BIND_AUTO_CREATE);
    if (!bound) throw new IOException("无法启动 PDF 读取服务");
    try {
      if (!connected.await(15, TimeUnit.SECONDS)) throw new IOException("PDF 读取服务启动超时");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new InterruptedIOException();
    }
    try (ParcelFileDescriptor read =
        ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY)) {
      int count = call(PdfRasterService.OPEN, read, 0, 0);
      if (count < 1) throw new IOException("PDF 没有页面");
      return count;
    }
  }

  File create(
      Library library,
      BitSet selection,
      boolean lowMemory,
      AtomicBoolean stop,
      ScanCopy.Update progress)
      throws IOException {
    if (selection.isEmpty()) throw new IOException("没有选中 PDF 页面");
    String id = Library.id();
    File stage = new File(library.base, ".convert-" + id), out = new File(library.base, id);
    if (!stage.mkdir()) throw new IOException("无法创建 PDF 副本");
    try {
      Library.Book book = new Library.Book(stage);
      book.rename("PDF · " + Library.defaultName().substring(3));
      for (int i = selection.nextSetBit(0); i >= 0; i = selection.nextSetBit(i + 1)) {
        if (stop.get()) throw new InterruptedIOException();
        if (stage.getUsableSpace() < 64_000_000) throw new IOException("可用空间不足");
        Library.Page page = new Library.Page(new File(stage, Library.id()));
        try (ParcelFileDescriptor write =
            ParcelFileDescriptor.open(
                page.raw,
                ParcelFileDescriptor.MODE_WRITE_ONLY
                    | ParcelFileDescriptor.MODE_CREATE
                    | ParcelFileDescriptor.MODE_TRUNCATE)) {
          call(PdfRasterService.PAGE, write, i, lowMemory ? 2450 : 3300);
        }
        page.originalPage();
        book.pages.add(page);
        progress.done(book.pages.size());
      }
      book.order();
      if (stop.get()) throw new InterruptedIOException();
      Files.move(stage.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE);
      return out;
    } finally {
      if (stage.exists()) Library.erase(stage);
    }
  }

  public void close() {
    if (service != null)
      try {
        call(PdfRasterService.CLOSE, null, 0, 0);
      } catch (Exception ignored) {
      }
    if (bound) {
      context.unbindService(connection);
      bound = false;
    }
    if (input != null) input.delete();
    service = null;
  }
}
