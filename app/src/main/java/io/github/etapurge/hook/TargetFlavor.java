package io.github.etapurge.hook;

import android.util.Log;

import java.util.Collections;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodDataList;

import io.github.etapurge.PurgeConfig;

/**
 * 目标 flavor 判定：上游 Eta 4.0.x 与 Eta Flat 4.x 的 release 包名相同
 * （都是 {@code io.github.mangi.eta}），只能靠结构特征区分。
 *
 * <p>判定顺序：包名后缀 → APK 字符串探针 → 版本名兜底。
 * 探针用 DexKit 查两个互斥标记：{@code delegation_depth: 1/1} 只在上游 Eta 存在
 * （SubagentContextEnvelope），{@code eta-gallery} 只在 Eta Flat 存在
 * （appendRichClientCapabilities）。两者都命中不到时按版本名推断并标记为 inferred。</p>
 */
public final class TargetFlavor {
    private TargetFlavor() {}

    public static final String ETA = "eta";
    public static final String ETA_FLAT = "etaflat";
    public static final String UNKNOWN = "unknown";

    /** 上游 Eta 独有：子代理上下文信封里的深度声明。 */
    static final String MARK_ETA = "delegation_depth: 1/1";
    /** Eta Flat 独有：富格式渲染能力段。 */
    static final String MARK_ETA_FLAT = "eta-gallery";

    public static String label(String flavor) {
        if (ETA_FLAT.equals(flavor)) return "Eta Flat";
        if (ETA.equals(flavor)) return "Eta";
        return "未知";
    }

    /** 包名后缀给出的先验：coexist / dev 变体只有 Eta Flat 的构建配置会产出。 */
    public static String fromPackage(String pkg) {
        if (pkg == null) return UNKNOWN;
        if (pkg.endsWith(".coexist") || pkg.endsWith(".dev")) return ETA_FLAT;
        return UNKNOWN;
    }

    /**
     * 结构探针。结果写入 {@code ctx.flavor} 与 {@code ctx.flavorSource}。
     * DexKit 不可用时回退到版本名推断。
     */
    public static void detect(TargetResolver.Context ctx) {
        if (ctx == null) return;
        String byPackage = fromPackage(ctx.packageName);
        if (!UNKNOWN.equals(byPackage)) {
            ctx.flavor = byPackage;
            ctx.flavorSource = "package-suffix";
            return;
        }
        try {
            boolean hasEta = TargetResolver.apkHasString(ctx, MARK_ETA);
            boolean hasFlat = TargetResolver.apkHasString(ctx, MARK_ETA_FLAT);
            if (hasEta && !hasFlat) {
                ctx.flavor = ETA;
                ctx.flavorSource = "probe:" + MARK_ETA;
                return;
            }
            if (hasFlat && !hasEta) {
                ctx.flavor = ETA_FLAT;
                ctx.flavorSource = "probe:" + MARK_ETA_FLAT;
                return;
            }
            if (hasEta && hasFlat) {
                ctx.flavor = ETA_FLAT;
                ctx.flavorSource = "probe:both->flat";
                return;
            }
        } catch (Throwable t) {
            HookRuntime.log(Log.WARN, "flavor probe failed", t);
        }
        // 兜底：版本名。Eta Flat 从 4.1.0 起与上游 4.0.x 分叉。
        String name = HookRuntime.targetVersionName();
        if (name != null && !name.isEmpty()) {
            ctx.flavor = name.startsWith("4.0.") ? ETA : ETA_FLAT;
            ctx.flavorSource = "version-name:" + name;
            return;
        }
        ctx.flavor = UNKNOWN;
        ctx.flavorSource = "none";
    }

    /** 该 flavor 下子代理深度提升是否结构上可用。 */
    public static boolean subagentDepthSupported(String flavor) {
        return ETA.equals(flavor) || UNKNOWN.equals(flavor);
    }

    /** 该 flavor 是否应当启用 Eta 4.0.2 的已知混淆描述符。 */
    public static boolean usesKnown402(String flavor) {
        return ETA.equals(flavor) || UNKNOWN.equals(flavor);
    }

    static MethodDataList findUsingString(DexKitBridge bridge, String needle) {
        FindMethod find = new FindMethod();
        MethodMatcher matcher = new MethodMatcher();
        matcher.usingStrings(Collections.singletonList(needle), StringMatchType.Contains, false);
        find.matcher(matcher);
        return bridge.findMethod(find);
    }

    /** 供日志与状态页展示。 */
    public static String describe(TargetResolver.Context ctx) {
        if (ctx == null) return UNKNOWN;
        return ctx.flavor + " (" + ctx.flavorSource + ")";
    }

    /** 该包是否在模块作用域内。 */
    public static boolean inScope(String pkg) {
        return PurgeConfig.isTargetPackage(pkg);
    }
}
