package io.github.shellmind;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Locale;

/**
 * 纯 Android Framework 轻量 APK 安装共享提供器（零 AndroidX 依赖）：
 * 仅允许只读访问 {@code getCacheDir()/app_updates/*.apk}，用于应用内校验 SHA-256 后的原地覆盖更新。
 */
public class UpdateApkProvider extends ContentProvider {

    public static final String UPDATE_DIR_NAME = "app_updates";
    public static final String MIME_APK = "application/vnd.android.package-archive";

    public static String getAuthority(Context ctx) {
        String pkg = (ctx != null && ctx.getPackageName() != null && !ctx.getPackageName().isEmpty())
                ? ctx.getPackageName()
                : "io.github.shellmind";
        return pkg + ".updateapkprovider";
    }

    public static File getUpdateDir(Context ctx) {
        if (ctx == null) return null;
        File dir = new File(ctx.getCacheDir(), UPDATE_DIR_NAME);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static Uri getUriForApkFile(Context ctx, File apkFile) {
        if (ctx == null || apkFile == null) return null;
        String name = apkFile.getName();
        if (!isSafeApkFileName(name)) return null;
        return new Uri.Builder()
                .scheme("content")
                .authority(getAuthority(ctx))
                .appendPath(name)
                .build();
    }

    public static File resolveApkFile(Context ctx, Uri uri) {
        if (ctx == null || uri == null) return null;
        String seg = uri.getLastPathSegment();
        if (!isSafeApkFileName(seg)) return null;
        File dir = getUpdateDir(ctx);
        if (dir == null) return null;
        File target = new File(dir, seg.trim());
        try {
            String canonDir = dir.getCanonicalPath();
            String canonTarget = target.getCanonicalPath();
            if (!canonTarget.startsWith(canonDir + File.separator)) {
                return null;
            }
            return target;
        } catch (IOException e) {
            return null;
        }
    }

    static boolean isSafeApkFileName(String raw) {
        if (raw == null) return false;
        String clean = raw.trim();
        if (clean.isEmpty() || clean.contains("..") || clean.contains("/") || clean.contains("\\")) {
            return false;
        }
        return clean.toLowerCase(Locale.ROOT).endsWith(".apk");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return MIME_APK;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File file = resolveApkFile(getContext(), uri);
        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        if (file == null || !file.exists()) {
            return cursor;
        }
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            String col = cols[i];
            if (OpenableColumns.DISPLAY_NAME.equals(col)) {
                row[i] = file.getName();
            } else if (OpenableColumns.SIZE.equals(col)) {
                row[i] = file.length();
            } else if ("mime_type".equals(col)) {
                row[i] = MIME_APK;
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolveApkFile(getContext(), uri);
        if (file == null || !file.exists()) {
            throw new FileNotFoundException("Invalid or missing update APK URI: " + uri);
        }
        String m = mode != null ? mode.trim().toLowerCase(Locale.ROOT) : "r";
        if (!"r".equals(m)) {
            throw new FileNotFoundException("UpdateApkProvider only supports read-only mode");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        File file = resolveApkFile(getContext(), uri);
        if (file != null && file.exists() && file.delete()) {
            return 1;
        }
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
