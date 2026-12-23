package io.github.etapurge.hook;

import android.content.SharedPreferences;
import android.util.Log;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipFile;

/**
 * 目标方法定位：外部覆盖 → 缓存 → 已知版本映射 → 未混淆类名 → DexKit 字符串锚点。
 *
 * <p>Eta 与 Eta Flat 的 release 都经过 R8 混淆，类名不可依赖；方法体里的字符串常量仍然保留，
 * 因此字符串锚点 + 形态校验是最稳定的定位方式。</p>
 *
 * <p>两者的 release 包名相同，flavor 由 {@link TargetFlavor} 先行判定：
 * Eta Flat 没有 {@code SubagentContextEnvelope} / {@code SubagentToolGuard}，
 * 也没有 {@code delegation_depth} 文案，所以子代理两个目标在 Eta Flat 上直接标记
 * {@code unsupported}，不参与缺失统计、也不会触发一键修复脚本。</p>
 */
public final class TargetResolver {
    private TargetResolver() {}

    public static final String GROUP_PROMPT = "prompt";
    public static final String GROUP_RETRY = "retry";
    public static final String GROUP_COMPACTION = "compaction";
    public static final String GROUP_PERMISSION = "permission";
    public static final String GROUP_SUBAGENT = "subagent";

    /** 上游 Eta 4.0.2 的已知混淆描述符（Eta Flat 4.7.2 的 R8 映射不同，不适用）。 */
    private static final Map<String, String> KNOWN_402 = new HashMap<>();
    static {
        KNOWN_402.put("prompt.messages",
                "Lnu;->a(Lsp;Ld66;Lzn;ZLli5;Lcp6;Ljava/lang/String;Lrj;Ljava/util/Set;)Lwu3;");
        KNOWN_402.put("retry.complete",
                "Ldf7;->h(ILba5;Lou;Lzu;Ld8;Lkn;Li5;)Ldr;");
        KNOWN_402.put("compaction.compact",
                "Ldi;->a(Ldi;I)V");
        KNOWN_402.put("permission.permissions",
                "Lcg2;->X(Landroid/content/SharedPreferences;)Lxw;");
        KNOWN_402.put("subagent.envelope",
                "Lv15;->C(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;ZZZZLcp6;)Ljava/lang/String;");
    }

    public static final class Context {
        public ClassLoader classLoader;
        public String apkPath;
        public File cacheDir;
        public long versionCode;
        /** 当前注入的目标包名（release / coexist / dev）。 */
        public String packageName;
        /** {@link TargetFlavor} 判定结果。 */
        public String flavor = TargetFlavor.UNKNOWN;
        public String flavorSource = "none";
    }

    // ---------------- 各目标 ----------------

    public static Method resolvePromptMessages(Context ctx) {
        return resolve(ctx, "prompt.messages", "prompt", "系统提示词注入点",
                new Validator() {
                    @Override
                    public boolean ok(Method m) {
                        return m.getParameterCount() == 9
                                && Collection.class.isAssignableFrom(m.getReturnType());
                    }
                },
                "io.github.mangi.eta.agent.model.AgentPromptBuilder", "buildSystemMessages", 9,
                new String[][] {
                        { "<identity>", "<principles>" },
                        { "<principles>", "<tool_routing>" },
                        { "</gui>", "</style>" },
                        { "手机状态、个人记录或实时信息" },
                        { "<roleplay_boundary>", "<identity>" },
                        { "<tool_routing>", "</gui>" },
                        // Eta Flat 把提示词正文搬进了 buildCoreSystemPrompt，
                        // buildSystemMessages 体内只剩下面这几个常量（R8 内联 const val 后）。
                        { "memory_get", "skills_read" },
                        { "app_inspect", "subagent" },
                        { "memory_get" },
                        { "skills_read" },
                });
    }

    /**
     * 核心系统提示词构建点（返回 String）。
     *
     * <p>Eta Flat 把提示词正文拆进了 {@code buildCoreSystemPrompt}，
     * {@code buildSystemMessages} 本身可能不含任何字符串常量，DexKit 锚点落在
     * {@code buildSystemMessages} 上会失配。这个目标专门兜住那种结构：
     * 直接改写返回的 String，覆盖范围与改写整个 system 消息列表等价。</p>
     */
    public static Method resolvePromptCore(Context ctx) {
        return resolve(ctx, "prompt.core", "prompt", "核心系统提示词改写点",
                new Validator() {
                    @Override
                    public boolean ok(Method m) {
                        if (m.getReturnType() != String.class) return false;
                        Class<?>[] p = m.getParameterTypes();
                        // 上游 9 参 / Eta Flat 10 参；两者第 2 个参数都是 rootAvailable: Boolean。
                        return p.length >= 8 && p.length <= 10 && p[1] == boolean.class;
                    }
                },
                "io.github.mangi.eta.agent.model.AgentPromptBuilder", "buildCoreSystemPrompt", 10,
                new String[][] {
                        { "<identity>", "<principles>" },
                        { "<identity>", "</style>" },
                        { "<principles>", "手机状态、个人记录或实时信息" },
                        { "<roleplay_boundary>", "<identity>" },
                });
    }

    public static Method resolveModelRetry(Context ctx) {
        return resolve(ctx, "retry.complete", "retry", "模型响应重试点",
                new Validator() {
                    @Override
                    public boolean ok(Method m) {
                        Class<?>[] p = m.getParameterTypes();
                        return p.length == 7 && p[0] == int.class && m.getReturnType() != void.class;
                    }
                },
                "io.github.mangi.eta.agent.model.provider.AgentModelRetry", "complete", 7,
                new String[][] {
                        { "已重试", "已保留此前完成的工具结果" },
                        { "已重试" },
                        { "已保留此前完成的工具结果" },
                        { "MODEL_RETRY" },
                });
    }

    public static Method resolveCompactor(Context ctx) {
        return resolve(ctx, "compaction.compact", "compaction", "上下文压缩兜底点",
                new Validator() {
                    @Override
                    public boolean ok(Method m) {
                        if (m.getReturnType() != void.class) return false;
                        Class<?>[] p = m.getParameterTypes();
                        // R8 默认参数桥接：(self, int mask)
                        if (p.length == 2 && p[1] == int.class) return true;
                        // 未混淆：上游 compact(force, final) / Eta Flat compact(force, final, retainRecentTail)
                        if (p.length >= 2 && p.length <= 3) {
                            boolean allBool = true;
                            for (Class<?> t : p) {
                                if (t != boolean.class) { allBool = false; break; }
                            }
                            if (allBool) return true;
                        }
                        // R8 保留默认参数时的桥接：(ZZZI) / (ZZI)
                        if (p.length >= 3 && p.length <= 4 && p[p.length - 1] == int.class) {
                            boolean allBool = true;
                            for (int i = 0; i < p.length - 1; i++) {
                                if (p[i] != boolean.class) { allBool = false; break; }
                            }
                            if (allBool) return true;
                        }
                        // Kotlin compact$default 静态桥接：(Session, ZZZ, I, Object)
                        if (p.length == 6
                                && p[0] == m.getDeclaringClass()
                                && p[1] == boolean.class && p[2] == boolean.class
                                && p[3] == boolean.class && p[4] == int.class
                                && p[5] == Object.class) {
                            return true;
                        }
                        return false;
                    }
                },
                "io.github.mangi.eta.agent.model.AgentContextSession", "compact", 3,
                new String[][] {
                        { "CONTEXT_CHECKPOINT_FAILED" },
                        { "CONTEXT_SUMMARY_FAILED" },
                        { "CONTEXT_CHECKPOINT_FAILED", "CONTEXT_SUMMARY_FAILED" },
                        { "CONTEXT_NOT_COMPACTABLE" },
                });
    }

    public static Method resolvePermissions(Context ctx) {
        return resolve(ctx, "permission.permissions", "permission", "运行时权限策略点",
                new Validator() {
                    @Override
                    public boolean ok(Method m) {
                        Class<?>[] p = m.getParameterTypes();
                        if (p.length != 1 || p[0] != SharedPreferences.class) return false;
                        return Reflect.countFieldsOfType(m.getReturnType(), boolean.class) >= 6;
                    }
                },
                "io.github.mangi.eta.agent.runtime.AgentRuntimePolicy", "permissions", 1,
                new String[][] {
                        { "agent_terminal_tools", "agent_browser_tools", "agent_subagent_enabled" },
                        { "agent_terminal_tools", "agent_browser_tools" },
                        { "agent_auto_compaction_enabled", "agent_subagent_enabled" },
                        { "agent_terminal_tools", "agent_virtual_display_enabled" },
                });
    }

    public static Method resolveSubagentEnvelope(Context ctx) {
        if (!TargetFlavor.subagentDepthSupported(ctx == null ? null : ctx.flavor)) {
            recordUnsupported("subagent.envelope", "子代理上下文信封",
                    "Eta Flat 无 SubagentContextEnvelope 与 delegation_depth 文案，深度提升不适用");
            return null;
        }
        return resolve(ctx, "subagent.envelope", "subagent", "子代理上下文信封",
                new Validator() {
                    @Override
                    public boolean ok(Method m) {
                        return m.getParameterCount() >= 8
                                && m.getReturnType() == String.class;
                    }
                },
                "io.github.mangi.eta.agent.subagent.SubagentContextEnvelope",
                "wrapInitialPrompt", 9,
                new String[][] {
                        { "delegation_depth: 1/1" },
                        { "delegation_depth:" },
                        { "subagent_context>" },
                });
    }

    public static Method resolveSubagentGuard(Context ctx) {
        if (!TargetFlavor.subagentDepthSupported(ctx == null ? null : ctx.flavor)) {
            recordUnsupported("subagent.guard", "子代理嵌套守卫",
                    "Eta Flat 用 SubagentProfile.FORBIDDEN_TOOLS 与子配置 subagentTools=false "
                            + "结构性禁止嵌套，无独立守卫方法可 Hook");
            return null;
        }
        Method m = resolve(ctx, "subagent.guard", "subagent", "子代理嵌套守卫",
                new Validator() {
                    @Override
                    public boolean ok(Method m) {
                        return m.getParameterCount() == 3
                                && m.getParameterTypes()[0] == String.class
                                && m.getParameterTypes()[1] == String.class
                                && m.getParameterTypes()[2] == boolean.class;
                    }
                },
                "io.github.mangi.eta.agent.subagent.SubagentToolGuard", "evaluate", 3,
                new String[][] { null });
        if (m == null) {
            recordUnsupported("subagent.guard", "子代理嵌套守卫",
                    "Eta release 中守卫被内联，仅 Debug 可 Hook");
        }
        return m;
    }

    private static void recordUnsupported(String id, String description, String detail) {
        HookRuntime.recordResolution(id, GROUP_SUBAGENT, description,
                HookRuntime.STATE_UNSUPPORTED, detail, null, "none");
        HookRuntime.recordHook(id, GROUP_SUBAGENT, description,
                HookRuntime.STATE_UNSUPPORTED, detail);
    }

    public static Method resolveSystemMessageConstructor(Class<?> systemClass) {
        return null;
    }

    private interface Validator {
        boolean ok(Method m);
    }

    private static Method resolve(Context ctx, String id, String group, String desc,
                                  Validator validator, String debugClass, String debugMethod, int debugParams,
                                  String[][] anchorSets) {
        if (ctx == null) return null;
        Method m = null;
        String source = null;

        // 0) 外部覆盖 targets.json（升级后由 reanchor.py 生成，优先级最高）
        String override = TargetOverrides.get(ctx.packageName, id);
        if (override != null) {
            try {
                Method cand = Reflect.methodFromDescriptor(override, ctx.classLoader);
                if (validator.ok(cand)) {
                    m = cand;
                    source = "override";
                } else {
                    HookRuntime.log(Log.WARN, "override 形态校验失败: " + id, null);
                }
            } catch (Throwable t) {
                HookRuntime.log(Log.WARN, "override 无法解析: " + id + " " + t.getClass().getSimpleName(), null);
            }
        }

        // 1) 缓存
        String cached = m == null ? readCache(ctx, id) : null;
        if (cached != null) {
            try {
                m = Reflect.methodFromDescriptor(cached, ctx.classLoader);
                if (validator.ok(m)) {
                    source = "cache";
                } else {
                    m = null;
                }
            } catch (Throwable ignored) {
                m = null;
            }
        }

        // 2) 已知版本映射（只对上游 Eta 4.0.2 生效；Eta Flat 的 R8 映射不同，
        //    硬套会命中同名同形的无关方法）
        if (m == null && TargetFlavor.usesKnown402(ctx.flavor) && KNOWN_402.containsKey(id)) {
            String d = KNOWN_402.get(id);
            try {
                Method cand = Reflect.methodFromDescriptor(d, ctx.classLoader);
                if (validator.ok(cand)) {
                    m = cand;
                    source = "known";
                }
            } catch (Throwable ignored) {
            }
        }

        // 3) 未混淆类名（Debug 构建）
        if (m == null && debugClass != null) {
            try {
                Class<?> c = Class.forName(debugClass, false, ctx.classLoader);
                Method cand = findByNameAndCount(c, debugMethod, debugParams);
                if (cand == null) {
                    // Eta Flat 与上游的参数个数可能不同，退一步只按名字找唯一方法
                    cand = findByName(c, debugMethod);
                }
                if (cand != null && validator.ok(cand)) {
                    m = cand;
                    source = "debug-name";
                }
            } catch (Throwable ignored) {
            }
        }

        // 4) DexKit 字符串锚点（多组备选：提示词改写时后一组通常仍能命中）
        if (m == null && anchorSets != null) {
            int index = 0;
            for (String[] anchors : anchorSets) {
                index++;
                if (anchors == null || anchors.length == 0 || anchors[0] == null) continue;
                try {
                    Method cand = dexkitResolve(ctx, id, anchors, validator);
                    if (cand != null) {
                        m = cand;
                        source = "dexkit#" + index;
                        break;
                    }
                } catch (Throwable t) {
                    HookRuntime.log(Log.WARN, "DexKit 解析失败: " + id + " set#" + index, t);
                }
            }
        }

        if (m == null) {
            HookRuntime.recordResolution(id, group, desc, HookRuntime.STATE_MISSING,
                    "未找到唯一目标（目标版本或结构可能已变化）", null, null);
            return null;
        }
        String key = Reflect.methodKey(m);
        HookRuntime.recordResolution(id, group, desc, HookRuntime.STATE_INSTALLED,
                null, key, source);
        if (!"cache".equals(source)) writeCache(ctx, id, key);
        HookRuntime.log(Log.INFO, "resolve " + id + " via " + source + ": " + key, null);
        return m;
    }

    private static Method findByNameAndCount(Class<?> c, String name, int count) {
        Method match = null;
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != count) continue;
            if (m.isSynthetic() || m.isBridge()) continue;
            if (match != null) return null; // 不唯一时不猜
            match = m;
        }
        return match;
    }

    private static Method findByName(Class<?> c, String name) {
        Method match = null;
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(name)) continue;
            if (m.isSynthetic() || m.isBridge()) continue;
            if (match != null) return null;
            match = m;
        }
        return match;
    }

    private static Method dexkitResolve(Context ctx, String id, String[] anchors, Validator validator) {
        DexKitBridge bridge = getBridge(ctx);
        if (bridge == null) return null;
        FindMethod find = new FindMethod();
        MethodMatcher matcher = new MethodMatcher();
        matcher.usingStrings(Arrays.asList(anchors), StringMatchType.Contains, false);
        find.matcher(matcher);
        List<MethodData> found = bridge.findMethod(find);
        Method unique = null;
        String desc = null;
        int count = 0;
        for (MethodData md : found) {
            try {
                Method m = md.getMethodInstance(ctx.classLoader);
                if (!validator.ok(m)) continue;
                count++;
                unique = m;
                desc = md.getDescriptor();
            } catch (Throwable ignored) {
            }
        }
        if (count == 1 && unique != null) {
            HookRuntime.log(Log.INFO, "dexkit " + id + " unique match: " + desc, null);
            return unique;
        }
        HookRuntime.log(Log.WARN, "dexkit " + id + " matches=" + count, null);
        return null;
    }

    /** APK 里是否存在使用该字符串常量的方法（flavor 探针用）。 */
    public static boolean apkHasString(Context ctx, String needle) {
        if (ctx == null || needle == null) return false;
        DexKitBridge bridge = getBridge(ctx);
        if (bridge == null) return false;
        try {
            MethodDataList found = TargetFlavor.findUsingString(bridge, needle);
            return found != null && !found.isEmpty();
        } catch (Throwable t) {
            HookRuntime.log(Log.WARN, "apk string probe failed: " + needle, t);
            return false;
        }
    }

    private static DexKitBridge bridge;
    private static boolean bridgeFailed;
    private static boolean nativeLoaded;

    private static synchronized DexKitBridge getBridge(Context ctx) {
        if (bridge != null) return bridge;
        if (bridgeFailed) return null;
        try {
            loadNative(ctx);
            DexKitBridge created = DexKitBridge.create(ctx.apkPath);
            if (created == null || !created.isValid()) {
                if (created != null) created.close();
                bridgeFailed = true;
                return null;
            }
            bridge = created;
            return bridge;
        } catch (Throwable t) {
            HookRuntime.log(Log.WARN, "DexKit 初始化失败", t);
            bridgeFailed = true;
            return null;
        }
    }

    private static synchronized void loadNative(Context ctx) throws Exception {
        if (nativeLoaded) return;
        try {
            System.loadLibrary("dexkit");
            nativeLoaded = true;
            return;
        } catch (Throwable ignored) {
        }
        File dir = new File(ctx.cacheDir, "native");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, "libdexkit.so");
        extractNativeFromModuleApk(out);
        System.load(out.getAbsolutePath());
        nativeLoaded = true;
    }

    private static void extractNativeFromModuleApk(File out) throws Exception {
        android.content.pm.ApplicationInfo info = HookRuntime.moduleInfo();
        if (info == null || info.sourceDir == null) throw new IllegalStateException("module apk path unavailable");
        String[] abis;
        if (android.os.Process.is64Bit()) {
            abis = android.os.Build.SUPPORTED_64_BIT_ABIS;
        } else {
            abis = android.os.Build.SUPPORTED_32_BIT_ABIS;
        }
        try (ZipFile zip = new ZipFile(info.sourceDir)) {
            String chosen = null;
            for (String abi : abis) {
                String entry = "lib/" + abi + "/libdexkit.so";
                if (zip.getEntry(entry) != null) {
                    chosen = entry;
                    break;
                }
            }
            if (chosen == null) chosen = "lib/arm64-v8a/libdexkit.so";
            java.util.zip.ZipEntry ze = zip.getEntry(chosen);
            if (ze == null) throw new IllegalStateException("libdexkit.so missing in module apk");
            long expected = ze.getSize();
            if (out.exists() && expected > 0 && out.length() == expected) return;
            try (InputStream in = zip.getInputStream(ze);
                 OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                os.flush();
            }
            out.setReadable(true, false);
            out.setExecutable(true, false);
        }
    }

    /** 缓存按「包名 + versionCode」隔离，避免 coexist / dev / release 互相串味。 */
    private static File cacheFile(Context ctx) {
        if (!ctx.cacheDir.exists()) ctx.cacheDir.mkdirs();
        String pkg = ctx.packageName == null ? "unknown" : ctx.packageName;
        return new File(ctx.cacheDir, "resolved-" + pkg + "-" + ctx.versionCode + ".properties");
    }

    private static String readCache(Context ctx, String key) {
        try {
            File f = cacheFile(ctx);
            if (!f.exists()) return null;
            Properties p = new Properties();
            try (InputStream in = new java.io.FileInputStream(f)) {
                p.load(in);
            }
            return p.getProperty(key);
        } catch (Throwable t) {
            return null;
        }
    }

    private static synchronized void writeCache(Context ctx, String key, String value) {
        try {
            File f = cacheFile(ctx);
            Properties p = new Properties();
            if (f.exists()) {
                try (InputStream in = new java.io.FileInputStream(f)) {
                    p.load(in);
                }
            }
            p.setProperty(key, value);
            try (OutputStream out = new FileOutputStream(f)) {
                p.store(out, "eta-purge resolved targets");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 目标列表（供状态页与修复脚本使用）。 */
    public static List<String> targetIds() {
        List<String> out = new ArrayList<>();
        out.add("prompt.messages");
        out.add("prompt.core");
        out.add("retry.complete");
        out.add("compaction.compact");
        out.add("permission.permissions");
        out.add("subagent.envelope");
        out.add("subagent.guard");
        return out;
    }

    static boolean isStatic(Method m) {
        return Modifier.isStatic(m.getModifiers());
    }
}
