package com.kmdgc.c2guard;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal self-contained share provider (no AndroidX dependency, no new permission, non-exported).
 * Only serves ZIP files already generated under TVGuard's diagnostic directories.
 */
public class DiagnosticShareProvider extends ContentProvider {
    static Uri uriFor(File file) {
        return new Uri.Builder().scheme("content").authority("com.kmdgc.c2guard.diagnosticshare")
                .path(file.getAbsolutePath()).build();
    }

    private File resolveSafe(Uri uri) throws FileNotFoundException {
        String raw = uri.getPath();
        if (raw == null) throw new FileNotFoundException("empty path");
        try {
            File f = new File(raw).getCanonicalFile();
            File base1 = getContext().getExternalFilesDir("diagnostics");
            File base2 = new File(getContext().getFilesDir(), "diagnostics/exported");
            File base3 = new File(getContext().getFilesDir(), "updates");
            String p = f.getCanonicalPath();
            boolean insideZip = ((base1 != null && p.startsWith(base1.getCanonicalPath() + File.separator))
                    || (base2 != null && p.startsWith(base2.getCanonicalPath() + File.separator))) && p.endsWith(".zip");
            boolean insideApk = base3 != null && p.startsWith(base3.getCanonicalPath() + File.separator) && p.endsWith(".apk");
            if ((!insideZip && !insideApk) || !f.isFile()) throw new FileNotFoundException("outside allowed dirs");
            return f;
        } catch (Exception e) {
            throw new FileNotFoundException("rejected uri");
        }
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) {
        String p = uri.getPath();
        return (p != null && p.endsWith(".apk")) ? "application/vnd.android.package-archive" : "application/zip";
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File f = resolveSafe(uri);
            String[] cols = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
            MatrixCursor c = new MatrixCursor(cols, 1);
            MatrixCursor.RowBuilder r = c.newRow();
            for (String col : cols) {
                if (OpenableColumns.DISPLAY_NAME.equals(col)) r.add(f.getName());
                else if (OpenableColumns.SIZE.equals(col)) r.add(f.length());
                else r.add(null);
            }
            return c;
        } catch (Exception e) { return new MatrixCursor(projection == null ? new String[0] : projection, 0); }
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read only");
        return ParcelFileDescriptor.open(resolveSafe(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
}
