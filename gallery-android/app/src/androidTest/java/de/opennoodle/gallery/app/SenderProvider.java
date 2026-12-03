package de.opennoodle.gallery.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;

/**
 * Files of another app, as senders have them: a photo and a clip, a document that says what it is, one named to climb out of a
 * folder, one far too large, one its provider will not open, and one whose type the provider does not know. Java, because the
 * test package runs it in a process of its own, without the app's Kotlin.
 */
public final class SenderProvider extends ContentProvider {
  public static final String AUTHORITY = "de.opennoodle.gallery.test.sender";
  public static final byte[] PNG = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfz0AEYBxVSF+FABJADveWkH6oAAAAAElFTkSuQmCC");

  /** New bytes each run of this process, so that the server takes them as new. */
  private static final long SALT = System.currentTimeMillis();

  public static Uri uri(String name) {
    return Uri.parse("content://" + AUTHORITY + "/" + name);
  }

  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public String getType(Uri uri) {
    String name = String.valueOf(uri.getLastPathSegment());
    switch (name) {
      case "photo.png": case "evil": case "renamed": return "image/png";
      case "clip.mp4": return "video/mp4";
      case "doc": return "application/pdf";
      case "huge": case "denied": return "image/jpeg";
      case "unknown": return "application/octet-stream";
      default: return null;
    }
  }

  @Override
  public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
    String last = String.valueOf(uri.getLastPathSegment());
    String name;
    switch (last) {
      case "evil": name = "../../shared_prefs/‮gpj.xml"; break;
      case "renamed": name = "Holiday"; break;
      case "unknown": name = "unknown.png"; break;
      default: name = last;
    }
    long size = "huge".equals(last) ? Long.MAX_VALUE / 2 : bytesOf(last).length;
    MatrixCursor cursor = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
    cursor.addRow(new Object[] {name, size});
    return cursor;
  }

  @Override
  public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    String last = String.valueOf(uri.getLastPathSegment());
    if ("denied".equals(last)) throw new SecurityException("not for you");
    File file = new File(getContext().getCacheDir(), "sent-" + last);
    try (FileOutputStream out = new FileOutputStream(file)) {
      out.write(bytesOf(last));
    } catch (IOException e) {
      throw new FileNotFoundException(e.getMessage());
    }
    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
  }

  private byte[] bytesOf(String name) {
    if ("clip.mp4".equals(name)) {
      try (InputStream in = getContext().getAssets().open("red.mp4")) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) > 0) out.write(buffer, 0, count);
        return out.toByteArray();
      } catch (IOException e) {
        return new byte[0];
      }
    }
    // A picture of its own color, which any decoder reads.
    Bitmap bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(0xff000000 | ((name + " " + SALT).hashCode() & 0xffffff));
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
    return out.toByteArray();
  }

  @Override
  public Uri insert(Uri uri, ContentValues values) {
    return null;
  }

  @Override
  public int delete(Uri uri, String selection, String[] args) {
    return 0;
  }

  @Override
  public int update(Uri uri, ContentValues values, String selection, String[] args) {
    return 0;
  }
}
