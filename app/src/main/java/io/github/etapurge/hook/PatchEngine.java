package io.github.etapurge.hook;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.etapurge.PatchTable;
import io.github.etapurge.PurgeConfig;

/**
 * 注入 / 清洗补丁的执行引擎（注入进程侧）。
 *
 * <p>补丁条数不再写死：容量按 {@link PatchTable} 当前表的最大 id 动态分配，
 * {@code patch_off} 里超出当前表的 id 会被忽略，新增补丁无需改常量。</p>
 */
public final class PatchEngine {
    private PatchEngine() {}

    /** 0=未运行 1=命中 2=互补覆盖 3=本段未出现 4=关闭 5=本变体不适用 */
    public static final int STATUS_IDLE = 0;
    public static final int STATUS_HIT = 1;
    public static final int STATUS_COVERED = 2;
    public static final int STATUS_ABSENT = 3;
    public static final int STATUS_OFF = 4;

    private static final int MIN_CAPACITY = 64;

    private static volatile boolean[] enabled = new boolean[MIN_CAPACITY + 1];
    private static volatile String lastOff;
    private static final Map<Integer, Integer> hits = new ConcurrentHashMap<>();
    private static final Map<Integer, Integer> lastStatus = new ConcurrentHashMap<>();
    private static volatile int scannedMessages;
    private static volatile long scannedChars;
    private static final AtomicLong LAST_BC = new AtomicLong(0L);

    static {
        Arrays.fill(enabled, true);
        enabled[0] = false;
    }

    /** 当前补丁表的最大 id；表为空时返回 0。 */
    public static int maxId() {
        int max = 0;
        for (PatchTable.Item it : PatchTable.items()) {
            if (it.id > max) max = it.id;
        }
        return max;
    }

    /** 当前补丁表条目数。 */
    public static int count() {
        return PatchTable.items().size();
    }

    private static synchronized boolean[] ensureCapacity(int maxId) {
        boolean[] cur = enabled;
        if (maxId < cur.length) return cur;
        boolean[] next = new boolean[Math.max(maxId + 1, cur.length * 2)];
        Arrays.fill(next, true);
        next[0] = false;
        // 保留旧开关状态：把已关闭的 id 继续视为关闭
        if (lastOff != null && !lastOff.isEmpty()) {
            for (String part : lastOff.split(",")) {
                String s = part.trim();
                if (s.isEmpty()) continue;
                try {
                    int id = Integer.parseInt(s);
                    if (id >= 1 && id < next.length) next[id] = false;
                } catch (Throwable ignored) {
                }
            }
        }
        enabled = next;
        return next;
    }

    public static synchronized void refresh(SharedPreferences prefs) {
        String off = PurgeConfig.getString(prefs, PurgeConfig.KEY_PATCH_OFF);
        if (off == null) off = "";
        int max = maxId();
        boolean[] en = ensureCapacity(max);
        if (lastOff != null && lastOff.equals(off)) return;
        lastOff = off;
        boolean[] next = Arrays.copyOf(en, en.length);
        Arrays.fill(next, true);
        next[0] = false;
        for (String part : off.split(",")) {
            String s = part.trim();
            if (s.isEmpty()) continue;
            try {
                int id = Integer.parseInt(s);
                if (id >= 1 && id < next.length) next[id] = false;
            } catch (Throwable ignored) {
            }
        }
        enabled = next;
    }

    private static boolean[] flags() {
        refresh(HookRuntime.prefs());
        return enabled;
    }

    private static boolean isOn(boolean[] en, int id) {
        return id >= 1 && id < en.length && en[id];
    }

    public static int enabledCleanCount() {
        boolean[] en = flags();
        int n = 0;
        for (PatchTable.Item it : PatchTable.items()) {
            if ("clean".equals(it.type) && isOn(en, it.id)) n++;
        }
        return n;
    }

    /** 当前表里第一条 type=inject 的 id；没有则返回 -1。 */
    public static int injectDirectiveId() {
        for (PatchTable.Item it : PatchTable.items()) {
            if ("inject".equals(it.type)) return it.id;
        }
        return -1;
    }

    /** 对一段系统提示/消息文本执行所有启用的清洗补丁，并统计命中。 */
    public static String apply(String content) {
        if (content == null || content.isEmpty()) return content;
        List<PatchTable.Item> items = PatchTable.items();
        if (items.isEmpty()) return content;
        boolean[] en = flags();
        String out = content;
        boolean anyNew = false;
        scannedChars += content.length();
        boolean[] matched = new boolean[en.length];
        for (PatchTable.Item it : items) {
            if (it.id >= 1 && it.id < en.length) {
                lastStatus.put(it.id, isOn(en, it.id) ? STATUS_IDLE : STATUS_OFF);
            }
        }
        for (PatchTable.Item it : items) {
            if (!"clean".equals(it.type)) continue;
            if (!isOn(en, it.id)) continue;
            Pattern p = it.compiledPattern();
            if (p == null) continue;
            try {
                Matcher m = p.matcher(out);
                int count = 0;
                while (m.find()) count++;
                if (count == 0) continue;
                String repl = it.replacement == null ? "" : it.replacement;
                out = p.matcher(out).replaceAll(Matcher.quoteReplacement(repl));
                if (it.id < matched.length) matched[it.id] = true;
                lastStatus.put(it.id, STATUS_HIT);
                Integer prev = hits.get(it.id);
                if (prev == null || prev == 0) anyNew = true;
                hits.merge(it.id, count, Integer::sum);
            } catch (Throwable t) {
                HookRuntime.log(android.util.Log.WARN, "patch " + it.id + " failed", t);
            }
        }
        // 未命中项归类：被互补补丁先消费 / 本段确实不出现 / 关闭
        for (PatchTable.Item it : items) {
            if (it.id < 1) continue;
            if (!isOn(en, it.id)) {
                lastStatus.put(it.id, STATUS_OFF);
                continue;
            }
            if (it.id < matched.length && matched[it.id]) continue;
            if (it.coveredBy >= 1 && it.coveredBy < matched.length && matched[it.coveredBy]) {
                lastStatus.put(it.id, STATUS_COVERED);
            } else {
                lastStatus.put(it.id, STATUS_ABSENT);
            }
        }
        scannedMessages++;
        if (anyNew) maybeBroadcast();
        return out;
    }

    /** 所有启用注入项的指令文本（拼到注入块末尾）。 */
    public static String directives() {
        boolean[] en = flags();
        StringBuilder sb = new StringBuilder();
        for (PatchTable.Item it : PatchTable.items()) {
            if (!"inject".equals(it.type)) continue;
            if (!isOn(en, it.id)) continue;
            if (it.directive == null || it.directive.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(it.directive);
        }
        return sb.toString();
    }

    public static void recordDirectiveHit(int id) {
        if (id < 1) return;
        Integer prev = hits.get(id);
        if (prev == null || prev == 0) maybeBroadcast();
        hits.merge(id, 1, Integer::sum);
    }

    public static JSONArray hitsJson() {
        boolean[] en = flags();
        JSONArray arr = new JSONArray();
        for (PatchTable.Item it : PatchTable.items()) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                Integer h = hits.get(it.id);
                Integer s = lastStatus.get(it.id);
                o.put("hits", h == null ? 0 : h);
                o.put("enabled", isOn(en, it.id));
                o.put("status", s == null ? STATUS_IDLE : s);
                o.put("coveredBy", it.coveredBy);
                arr.put(o);
            } catch (Throwable ignored) {
            }
        }
        return arr;
    }

    public static JSONObject scanStats() {
        JSONObject o = new JSONObject();
        try {
            o.put("messages", scannedMessages);
            o.put("chars", scannedChars);
        } catch (Throwable ignored) {
        }
        return o;
    }

    public static int totalHits() {
        int total = 0;
        for (Integer v : hits.values()) {
            if (v != null) total += v;
        }
        return total;
    }

    private static void maybeBroadcast() {
        long now = System.currentTimeMillis();
        long last = LAST_BC.get();
        if (now - last < 4000) return;
        if (LAST_BC.compareAndSet(last, now)) {
            try {
                HookRuntime.broadcastStatus();
            } catch (Throwable ignored) {
            }
        }
    }
}
