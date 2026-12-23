package io.github.etapurge.hook;

import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 外部锚点覆盖：读取方法描述符，优先于缓存/已知映射/DexKit。
 *
 * <p>目标升级后锚点漂移时，不需重新编译模块：用 {@code tools/reanchor.py} 生成映射，
 * 强停重开目标即生效。</p>
 *
 * <p>多目标包：优先读 {@code targets.<包名>.json}（coexist / dev / release 各一份，
 * 互不覆盖），找不到再回退到全局 {@code targets.json}。</p>
 */
public final class TargetOverrides {
    private TargetOverrides() {}

    public static final String FILE_NAME = "targets.json";

    private static volatile Map<String, String> cache = new HashMap<>();
    private static volatile long stamp = Long.MIN_VALUE;
    private static volatile String loadedFor;

    public static String fileNameFor(String packageName) {
        if (packageName == null || packageName.isEmpty()) return FILE_NAME;
        return "targets." + packageName + ".json";
    }

    public static void refresh(String packageName) {
        try {
            File f = file(packageName);
            if (f == null) {
                cache = new HashMap<>();
                stamp = Long.MIN_VALUE;
                loadedFor = packageName;
                return;
            }
            long s = f.lastModified() * 31 + f.length();
            if (s == stamp && (loadedFor == null || loadedFor.equals(packageName))) return;
            String text;
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[(int) Math.min(f.length(), 256 * 1024)];
                int off = 0, n;
                while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
                text = new String(buf, 0, off, StandardCharsets.UTF_8);
            }
            JSONObject json = new JSONObject(text);
            Map<String, String> map = new HashMap<>();
            java.util.Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String v = json.optString(k, "").trim();
                if (!v.isEmpty() && v.contains("->")) map.put(k, v);
            }
            cache = map;
            stamp = s;
            loadedFor = packageName;
            if (!map.isEmpty()) {
                HookRuntime.log(Log.INFO, f.getName() + " loaded: " + map.size() + " entries", null);
            }
        } catch (Throwable t) {
            HookRuntime.log(Log.WARN, "targets.json load failed: " + t.getClass().getSimpleName(), null);
        }
    }

    public static String get(String packageName, String id) {
        refresh(packageName);
        return cache.get(id);
    }

    public static int size(String packageName) {
        refresh(packageName);
        return cache.size();
    }

    /** 当前包专属文件优先，其次全局文件。 */
    private static File file(String packageName) {
        for (String dir : HookRuntime.candidateDirs()) {
            try {
                File scoped = new File(dir, fileNameFor(packageName));
                if (scoped.exists() && scoped.canRead()) return scoped;
            } catch (Throwable ignored) {
            }
        }
        for (String dir : HookRuntime.candidateDirs()) {
            try {
                File f = new File(dir, FILE_NAME);
                if (f.exists() && f.canRead()) return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
}
