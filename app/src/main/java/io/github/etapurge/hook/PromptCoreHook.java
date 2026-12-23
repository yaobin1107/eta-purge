package io.github.etapurge.hook;

import android.content.SharedPreferences;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.etapurge.PurgeConfig;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 核心系统提示词改写点（返回 String 的构建方法，例如 AgentPromptBuilder.buildCoreSystemPrompt）。
 *
 * <p>Eta Flat 把提示词正文拆进了 buildCoreSystemPrompt，buildSystemMessages 本身可能不含
 * 任何字符串常量，DexKit 锚点落在 buildSystemMessages 上会失配。这个 Hook 直接改写返回的
 * String，覆盖范围与改写整条 system 消息等价。</p>
 *
 * <p>清洗补丁是幂等的，因此与 {@code prompt.messages} 同时安装不会产生重复改写；
 * 注入块按 {@code contains} 去重，也不会重复追加。</p>
 */
public final class PromptCoreHook {
    private PromptCoreHook() {}

    private static final AtomicBoolean FIRED = new AtomicBoolean(false);

    public static XposedInterface.HookHandle install(XposedModule module, Method target) {
        return module.hook(target)
                .setPriority(XposedInterface.PRIORITY_DEFAULT)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("etapurge.prompt.core")
                .intercept(chain -> {
                    Object result = chain.proceed();
                    try {
                        if (!(result instanceof String)) return result;
                        List<Object> args = chain.getArgs();
                        // buildCoreSystemPrompt(config, rootAvailable, roleplayContext, ...)
                        boolean roleplay = args.size() >= 3 && args.get(2) != null;
                        if (FIRED.compareAndSet(false, true)) {
                            HookRuntime.recordHook("prompt.core.fired", "prompt",
                                    "核心提示词 Hook 已被调用", HookRuntime.STATE_INSTALLED,
                                    "args=" + args.size() + ", roleplay=" + roleplay
                                            + ", chars=" + ((String) result).length());
                            HookRuntime.broadcastStatus();
                        }
                        SharedPreferences prefs = HookRuntime.prefs();
                        String content = (String) result;
                        String patched = PromptHook.transformSystemText(content, prefs, roleplay);
                        if (patched.equals(content)) return result;
                        HookRuntime.recordHook("prompt.core.applied", "prompt",
                                "核心提示词改写已应用", HookRuntime.STATE_INSTALLED,
                                "in=" + content.length() + ", out=" + patched.length());
                        HookRuntime.broadcastStatus();
                        return patched;
                    } catch (Throwable t) {
                        HookRuntime.log(Log.WARN, "prompt core transform failed", t);
                        return result;
                    }
                });
    }

    /** 该 Hook 只在 master 打开时才有意义；这里给安装侧一个显式判断。 */
    static boolean enabled(SharedPreferences prefs) {
        return PurgeConfig.getBool(prefs, PurgeConfig.KEY_MASTER);
    }
}
