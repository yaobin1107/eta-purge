package io.github.etapurge;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** 共享的规则快照文件，供 UI 与目标注入进程共同读取。 */
public final class RuleStore {
    public static final String FILE_NAME = "rules.json";
    private static final String LEGACY_NAME = "etapurge-rules.json";
    /** 规则表本身按 flavor 无关（每条 pattern 同时覆盖两个变体的措辞），所以全局一份即可。 */
    private static final String[] DIRS = buildDirs();
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    /**
     * 候选目录。注入进程跑在目标 uid 下，只能写目标自己的外部目录，
     * 因此三个目标包目录必须排在模块目录之前，否则永远命中模块目录里的旧快照。
     */
    private static String[] buildDirs() {
        java.util.List<String> dirs = new java.util.ArrayList<>();
        for (String pkg : PurgeConfig.TARGET_PACKAGES) {
            dirs.add("/sdcard/Android/data/" + pkg + "/files");
            dirs.add("/storage/emulated/0/Android/data/" + pkg + "/files");
        }
        dirs.add(ConfigSync.SHARED_CONFIG_DIR);
        dirs.add(ConfigSync.SHARED_CONFIG_DIR_ALT);
        dirs.add("/sdcard/io.github.etapurge");
        dirs.add("/sdcard/Download/DSH-Go");
        return dirs.toArray(new String[0]);
    }

    private RuleStore() {}

    public static String readJson() {
        File f = existingFile();
        if (f == null) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            int limit = (int) Math.min(f.length(), MAX_BYTES);
            byte[] buf = new byte[limit];
            int off = 0;
            int n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            if (off == 0) return null;
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 规则文件指纹。调用方（PatchTable.items / PatchEngine.flags）在每条消息
     * 处理时都会触发，而 existingFile() 要对 6 个目录做 exists() 探测。
     * 这里加 500ms 结果缓存，避免高频 stat 拖慢注入进程。
     */
    private static volatile long cachedStamp = 0L;
    private static volatile long cachedStampAt = 0L;
    private static final long STAMP_TTL_MS = 500L;

    public static long stamp() {
        long now = System.currentTimeMillis();
        long at = cachedStampAt;
        if (at != 0L && now - at < STAMP_TTL_MS && now >= at) {
            return cachedStamp;
        }
        long v = 0L;
        try {
            File f = existingFile();
            if (f != null) v = f.lastModified() * 31L + f.length();
        } catch (Throwable ignored) {
            v = 0L;
        }
        cachedStamp = v;
        cachedStampAt = now;
        return v;
    }

    /** 写入/覆盖规则后主动失效缓存，保证立即生效。 */
    public static void invalidateStamp() {
        cachedStampAt = 0L;
    }

    public static boolean hasOverride() {
        return existingFile() != null;
    }

    public static boolean write(Context ctx, String json) {
        if (json == null || json.trim().isEmpty()) return false;
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        for (String dir : DIRS) {
            try {
                File d = new File(dir);
                if (!d.exists() && !d.mkdirs()) continue;
                if (!d.canWrite()) continue;
                File f = new File(d, FILE_NAME);
                try (FileOutputStream os = new FileOutputStream(f)) {
                    os.write(bytes);
                    os.flush();
                }
                invalidateStamp();
                return true;
            } catch (Throwable ignored) {
            }
        }
        try {
            File ext = ctx.getExternalFilesDir(null);
            if (ext != null) {
                if (!ext.exists() && !ext.mkdirs()) return false;
                try (FileOutputStream os = new FileOutputStream(new File(ext, FILE_NAME))) {
                    os.write(bytes);
                    os.flush();
                }
                return true;
            }
        } catch (Throwable ignored) {
        }
        return writeViaMediaStore(ctx, bytes);
    }

    private static File existingFile() {
        for (String dir : DIRS) {
            try {
                File f = new File(dir, FILE_NAME);
                if (f.exists() && f.canRead()) return f;
                File legacy = new File(dir, LEGACY_NAME);
                if (legacy.exists() && legacy.canRead()) return legacy;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean writeViaMediaStore(Context ctx, byte[] bytes) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            String rel = "Download/DSH-Go/";
            Uri uri = null;
            try (Cursor c = cr.query(collection,
                    new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.DISPLAY_NAME + "=? AND "
                            + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                    new String[]{LEGACY_NAME, rel}, null)) {
                if (c != null && c.moveToFirst()) {
                    uri = ContentUris.withAppendedId(collection, c.getLong(0));
                }
            } catch (Throwable ignored) {
            }
            if (uri == null) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, LEGACY_NAME);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
                uri = cr.insert(collection, cv);
            }
            if (uri == null) return false;
            try (OutputStream os = cr.openOutputStream(uri, "wt")) {
                if (os == null) return false;
                os.write(bytes);
                os.flush();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
