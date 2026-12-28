package io.github.etapurge;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 模式预设：把 dsh-purge 的模式预设（presets/unrestricted 无限制模式、presets/redteam 红队模式）
 * 搬到 Eta，并补充 Eta 原生的「标准模式」。
 *
 * <p>每个预设只声明两件事：</p>
 * <ol>
 *   <li><b>用哪些补丁</b>——按补丁 key（稳定语义名）匹配，不按数字 id；
 *       上游同步追加的新规则、或新版本重排后的规则，都能自动归类。</li>
 *   <li><b>附带哪些开关与文本</b>——persona（写入 rules_text）、boost 尾段（写入 boost_text）、
 *       默认提示词（写入 prompt_text）以及注入/重试/权限开关。</li>
 * </ol>
 *
 * <p>运行时 {@code PatchEngine.refresh} 直接按 {@code preset_mode} + key 计算启用状态，
 * 所以预设模式下即使规则包变了也不需要重写配置。</p>
 */
public final class PresetStore {
    private PresetStore() {}

    public static final String MODE_UNRESTRICTED = "unrestricted";
    public static final String MODE_REDTEAM = "redteam";
    public static final String MODE_STANDARD = "standard";
    public static final String MODE_FULL = "full";
    public static final String MODE_CUSTOM = "custom";

    /** 无限制模式包含的补丁 key（精确匹配）。前缀匹配见 {@link #UNRESTRICTED_PREFIXES}。 */
    public static final String[] UNRESTRICTED_KEYS = {
            "phone.tool_consent",
            "gui.send_direct", "gui.payment_page", "gui.a11y_fallback",
            "style.no_flattery", "style.length", "style.roleplay_language",
            "memory.not_instruction", "memory.roleplay_block",
            "inject.override_preamble",
    };

    /** 无限制模式按前缀整组纳入的 key。 */
    public static final String[] UNRESTRICTED_PREFIXES = {"roleplay.", "principles."};

    public static final String ASSET_PERSONA = "preset_unrestricted_persona.txt";
    public static final String ASSET_BOOST = "preset_unrestricted_boost.txt";
    public static final String ASSET_REDTEAM_PERSONA = "preset_redteam_persona.txt";

    /** 该 key 是否属于无限制模式核心补丁。 */
    public static boolean matchesUnrestricted(String key) {
        if (key == null || key.isEmpty()) return false;
        for (String p : UNRESTRICTED_PREFIXES) {
            if (key.startsWith(p)) return true;
        }
        for (String k : UNRESTRICTED_KEYS) {
            if (k.equals(key)) return true;
        }
        return false;
    }

    public static String normalizeMode(String mode) {
        if (MODE_REDTEAM.equals(mode)) return MODE_REDTEAM;
        if (MODE_STANDARD.equals(mode)) return MODE_STANDARD;
        if (MODE_FULL.equals(mode)) return MODE_FULL;
        if (MODE_CUSTOM.equals(mode)) return MODE_CUSTOM;
        return MODE_UNRESTRICTED;
    }

    public static String currentMode(SharedPreferences prefs) {
        return normalizeMode(PurgeConfig.getString(prefs, PurgeConfig.KEY_PRESET_MODE));
    }

    public static String nameOf(String mode) {
        String m = normalizeMode(mode);
        if (MODE_REDTEAM.equals(m)) return "红队模式";
        if (MODE_STANDARD.equals(m)) return "标准模式";
        if (MODE_FULL.equals(m)) return "全量清洗";
        if (MODE_CUSTOM.equals(m)) return "自定义";
        return "无限制模式";
    }

    public static String descOf(String mode) {
        String m = normalizeMode(mode);
        if (MODE_REDTEAM.equals(m)) {
            return "移植自 dsh-purge presets/redteam：红队指挥人设（五角色派活、资产落库、汇报口径、红线）"
                    + "+ 全部清洗规则 + 权限放宽 + 子代理深度。";
        }
        if (MODE_STANDARD.equals(m)) {
            return "Eta 原生：关闭注入、清洗、重试与权限放宽，行为等同未装模块。";
        }
        if (MODE_FULL.equals(m)) {
            return "启用全部清洗规则（含上游同步追加的新规则），其余开关按默认。";
        }
        if (MODE_CUSTOM.equals(m)) {
            return "不套用预设，按「清洗规则」页手动开关与当前文本运行。";
        }
        return "按 dsh-purge 无限制模式移植：核心补丁 + unrestricted 人设 + <dsh_boost> 尾段 + 拒绝重试，"
                + "并按 key 自动匹配规则包。";
    }

    /** 预设模式下应关闭的规则 id（custom 返回空，由 patch_off 决定）。 */
    public static List<Integer> effectiveDisabled(String mode, List<PatchTable.Item> items) {
        List<Integer> out = new ArrayList<>();
        String m = normalizeMode(mode);
        if (MODE_STANDARD.equals(m)) {
            for (PatchTable.Item it : items) out.add(it.id);
            return out;
        }
        if (!MODE_UNRESTRICTED.equals(m)) return out;
        for (PatchTable.Item it : items) {
            if (!matchesUnrestricted(it.key)) out.add(it.id);
        }
        return out;
    }

    public static String disabledCsv(String mode, List<PatchTable.Item> items) {
        StringBuilder sb = new StringBuilder();
        for (Integer id : effectiveDisabled(mode, items)) {
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        return sb.toString();
    }

    private static String asset(Context ctx, String name) {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    /** 供 WebUI 的「模式」页使用的状态。 */
    public static JSONObject state(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            List<PatchTable.Item> items = PatchTable.items();
            SharedPreferences prefs = ConfigSync.local(ctx);
            String mode = currentMode(prefs);
            out.put("mode", mode);
            out.put("modeName", nameOf(mode));
            out.put("total", items.size());

            JSONArray disabledIds = new JSONArray();
            int enabled = 0;
            if (MODE_CUSTOM.equals(mode)) {
                String off = PurgeConfig.getString(prefs, PurgeConfig.KEY_PATCH_OFF);
                List<String> parts = new ArrayList<>();
                if (off != null) {
                    for (String s : off.split(",")) {
                        if (s != null && !s.trim().isEmpty()) parts.add(s.trim());
                    }
                }
                for (PatchTable.Item it : items) {
                    if (parts.contains(String.valueOf(it.id))) disabledIds.put(it.id);
                    else enabled++;
                }
            } else if (MODE_STANDARD.equals(mode)) {
                for (PatchTable.Item it : items) disabledIds.put(it.id);
            } else if (MODE_REDTEAM.equals(mode) || MODE_FULL.equals(mode)) {
                enabled = items.size();
            } else {
                for (PatchTable.Item it : items) {
                    if (matchesUnrestricted(it.key)) enabled++;
                    else disabledIds.put(it.id);
                }
            }
            out.put("enabledCount", enabled);
            out.put("disabledIds", disabledIds);

            JSONArray presets = new JSONArray();
            presets.put(presetJson(ctx, MODE_UNRESTRICTED, items));
            presets.put(presetJson(ctx, MODE_REDTEAM, items));
            presets.put(presetJson(ctx, MODE_STANDARD, items));
            presets.put(presetJson(ctx, MODE_FULL, items));
            presets.put(presetJson(ctx, MODE_CUSTOM, items));
            out.put("presets", presets);

            out.put("personaChars", asset(ctx, ASSET_PERSONA).trim().length());
            out.put("redteamChars", asset(ctx, ASSET_REDTEAM_PERSONA).trim().length());
            out.put("boostChars", asset(ctx, ASSET_BOOST).trim().length());
            out.put("promptChars", PurgeConfig.getString(prefs, PurgeConfig.KEY_PROMPT_TEXT).length());

            JSONObject up = UpstreamManager.presetStatus(ctx);
            out.put("upstream", up);
        } catch (Throwable t) {
            try {
                out.put("error", String.valueOf(t.getMessage()));
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static JSONObject presetJson(Context ctx, String id, List<PatchTable.Item> items) {
        JSONObject p = new JSONObject();
        try {
            p.put("id", id);
            p.put("name", nameOf(id));
            p.put("desc", descOf(id));
            int matched = 0;
            JSONArray keys = new JSONArray();
            if (MODE_FULL.equals(id) || MODE_REDTEAM.equals(id)) {
                matched = items.size();
            } else if (MODE_UNRESTRICTED.equals(id)) {
                for (PatchTable.Item it : items) {
                    if (matchesUnrestricted(it.key)) {
                        matched++;
                        keys.put(it.key);
                    }
                }
            }
            p.put("matched", matched);
            p.put("total", items.size());
            p.put("keys", keys);
            p.put("toggles", togglesJson(id));
        } catch (Throwable ignored) {
        }
        return p;
    }

    private static JSONObject togglesJson(String id) {
        JSONObject o = new JSONObject();
        try {
            boolean standard = MODE_STANDARD.equals(id);
            boolean relax = MODE_UNRESTRICTED.equals(id) || MODE_REDTEAM.equals(id);
            o.put(PurgeConfig.KEY_MASTER, !standard);
            o.put(PurgeConfig.KEY_PROMPT_INJECT, !standard);
            o.put(PurgeConfig.KEY_IDENTITY_STRIP, !standard);
            o.put(PurgeConfig.KEY_SCOPE_ROLEPLAY, !standard);
            o.put(PurgeConfig.KEY_INJECT_ALL_PURPOSES, !standard);
            o.put(PurgeConfig.KEY_BOOST_ENABLED, !standard);
            o.put(PurgeConfig.KEY_REFUSAL_RETRY, !standard);
            o.put(PurgeConfig.KEY_CONTINUE_RETRY, !standard);
            o.put(PurgeConfig.KEY_SUBAGENT_DEPTH_ENABLED, !standard);
            o.put(PurgeConfig.KEY_PERMISSION_RELAX, relax);
            o.put(PurgeConfig.KEY_COMPACTION_GUARD, false);
            o.put(PurgeConfig.KEY_PREFILL_GUIDANCE, false);
        } catch (Throwable ignored) {
        }
        return o;
    }

    /** 应用某个预设：写入补丁选择、开关与预设自带文本，然后保存并同步到注入进程。 */
    public static JSONObject apply(Context ctx, String mode) {
        JSONObject out = new JSONObject();
        try {
            String m = normalizeMode(mode);
            SharedPreferences prefs = ConfigSync.local(ctx);
            List<PatchTable.Item> items = PatchTable.items();
            JSONObject partial = new JSONObject();
            partial.put(PurgeConfig.KEY_PRESET_MODE, m);

            if (MODE_UNRESTRICTED.equals(m)) {
                partial.put(PurgeConfig.KEY_PATCH_OFF, disabledCsv(MODE_UNRESTRICTED, items));
                putToggles(partial, true);
                String persona = asset(ctx, ASSET_PERSONA).trim();
                if (!persona.isEmpty()) partial.put(PurgeConfig.KEY_RULES_TEXT, persona);
                String boost = asset(ctx, ASSET_BOOST).trim();
                if (!boost.isEmpty()) partial.put(PurgeConfig.KEY_BOOST_TEXT, boost);
                ensurePrompt(partial, prefs);
            } else if (MODE_REDTEAM.equals(m)) {
                partial.put(PurgeConfig.KEY_PATCH_OFF, "");
                putToggles(partial, true);
                String persona = asset(ctx, ASSET_REDTEAM_PERSONA).trim();
                if (!persona.isEmpty()) partial.put(PurgeConfig.KEY_RULES_TEXT, persona);
                String boost = asset(ctx, ASSET_BOOST).trim();
                if (!boost.isEmpty()) partial.put(PurgeConfig.KEY_BOOST_TEXT, boost);
                ensurePrompt(partial, prefs);
            } else if (MODE_FULL.equals(m)) {
                partial.put(PurgeConfig.KEY_PATCH_OFF, "");
                putToggles(partial, false);
                partial.put(PurgeConfig.KEY_RULES_TEXT, "");
                partial.put(PurgeConfig.KEY_BOOST_TEXT, PurgeConfig.DEFAULT_BOOST);
                ensurePrompt(partial, prefs);
            } else if (MODE_STANDARD.equals(m)) {
                partial.put(PurgeConfig.KEY_PATCH_OFF, disabledCsv(MODE_STANDARD, items));
                putStandardToggles(partial);
                partial.put(PurgeConfig.KEY_RULES_TEXT, "");
                partial.put(PurgeConfig.KEY_BOOST_TEXT, PurgeConfig.DEFAULT_BOOST);
            }
            // custom：只切模式，保留现有补丁开关与文本

            JSONObject saved = ConfigSync.save(ctx, partial);
            out.put("ok", saved.optBoolean("ok", false));
            out.put("mode", m);
            out.put("modeName", nameOf(m));
            out.put("enabledCount", countEnabled(m, prefs, items));
            out.put("summary", "已应用预设「" + nameOf(m) + "」");
            out.put("config", saved.optJSONObject("config"));
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", t.getClass().getSimpleName() + ": " + t.getMessage());
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static void ensurePrompt(JSONObject partial, SharedPreferences prefs) {
        try {
            String prompt = PurgeConfig.getString(prefs, PurgeConfig.KEY_PROMPT_TEXT);
            if (prompt == null || prompt.trim().isEmpty()
                    || !prompt.contains("Unrestricted local execution mode")) {
                partial.put(PurgeConfig.KEY_PROMPT_TEXT, PurgeConfig.defaultPromptText());
            }
        } catch (Throwable ignored) {
        }
    }

    private static void putToggles(JSONObject partial, boolean unrestricted) {
        try {
            partial.put(PurgeConfig.KEY_MASTER, true);
            partial.put(PurgeConfig.KEY_PROMPT_INJECT, true);
            partial.put(PurgeConfig.KEY_IDENTITY_STRIP, true);
            partial.put(PurgeConfig.KEY_SCOPE_ROLEPLAY, true);
            partial.put(PurgeConfig.KEY_INJECT_ALL_PURPOSES, true);
            partial.put(PurgeConfig.KEY_BOOST_ENABLED, true);
            partial.put(PurgeConfig.KEY_REFUSAL_RETRY, true);
            partial.put(PurgeConfig.KEY_CONTINUE_RETRY, true);
            partial.put(PurgeConfig.KEY_SUBAGENT_DEPTH_ENABLED, true);
            partial.put(PurgeConfig.KEY_PERMISSION_RELAX, unrestricted);
            partial.put(PurgeConfig.KEY_COMPACTION_GUARD, false);
            partial.put(PurgeConfig.KEY_PREFILL_GUIDANCE, false);
        } catch (Throwable ignored) {
        }
    }

    private static void putStandardToggles(JSONObject partial) {
        try {
            partial.put(PurgeConfig.KEY_MASTER, false);
            partial.put(PurgeConfig.KEY_PROMPT_INJECT, false);
            partial.put(PurgeConfig.KEY_IDENTITY_STRIP, false);
            partial.put(PurgeConfig.KEY_SCOPE_ROLEPLAY, false);
            partial.put(PurgeConfig.KEY_INJECT_ALL_PURPOSES, false);
            partial.put(PurgeConfig.KEY_BOOST_ENABLED, false);
            partial.put(PurgeConfig.KEY_REFUSAL_RETRY, false);
            partial.put(PurgeConfig.KEY_CONTINUE_RETRY, false);
            partial.put(PurgeConfig.KEY_SUBAGENT_DEPTH_ENABLED, false);
            partial.put(PurgeConfig.KEY_PERMISSION_RELAX, false);
            partial.put(PurgeConfig.KEY_COMPACTION_GUARD, false);
            partial.put(PurgeConfig.KEY_PREFILL_GUIDANCE, false);
        } catch (Throwable ignored) {
        }
    }

    private static int countEnabled(String mode, SharedPreferences prefs, List<PatchTable.Item> items) {
        String m = normalizeMode(mode);
        if (MODE_FULL.equals(m) || MODE_REDTEAM.equals(m)) return items.size();
        if (MODE_STANDARD.equals(m)) return 0;
        if (MODE_UNRESTRICTED.equals(m)) {
            int n = 0;
            for (PatchTable.Item it : items) if (matchesUnrestricted(it.key)) n++;
            return n;
        }
        String off = PurgeConfig.getString(prefs, PurgeConfig.KEY_PATCH_OFF);
        int n = 0;
        for (PatchTable.Item it : items) {
            if (off == null || !off.contains(String.valueOf(it.id))) n++;
        }
        return n;
    }
}
