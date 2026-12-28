package io.github.etapurge;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Inflater;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 从 dsh-purge 仓库源码里取出「无限制模式」的三份正文（纯 Java，便于单测）：
 * <ol>
 *   <li>默认注入稿 —— 解 {@code lib/asset-table.js} 的 AES-256-GCM 加密槽（zlib 压缩）；</li>
 *   <li>boost 尾段 —— {@code lib/boost.js} 的 {@code BOOST_TEXT} 模板串；</li>
 *   <li>unrestricted 预设 persona —— {@code presets/unrestricted/agent.cordis.yml} 的 {@code prefix: |} 块。</li>
 * </ol>
 */
public final class PresetContent {
    private PresetContent() {}

    /** 与 dsh-purge lib/table-key.js 的 MIX 一致（拼接分隔符 \u001e，末尾再接一个分隔符与 MASK）。 */
    private static final String MIX_PREFIX =
            "cordis.slot.v2\u001edsh-purge\u001esurface:web|desktop\u001eov.table.1\u001e";

    public static String normalize(String s) {
        if (s == null) return "";
        return s.replace("\r\n", "\n").replace('\r', '\n').trim();
    }

    public static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String constString(String src, String name) throws Exception {
        Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*=\\s*\"([^\"]*)\"").matcher(src);
        if (!m.find()) throw new IllegalStateException("缺少常量 " + name);
        return m.group(1);
    }

    /** 解 lib/asset-table.js 的加密槽，返回默认注入稿正文。 */
    public static String decryptPrompt(String assetTableJs) throws Exception {
        if (assetTableJs == null) throw new IllegalArgumentException("asset-table.js 为空");
        int a = assetTableJs.indexOf("SLOT_ROWS");
        int b = assetTableJs.indexOf("];", a);
        if (a < 0 || b < 0) throw new IllegalStateException("SLOT_ROWS 未找到");
        String rows = assetTableJs.substring(a, b);
        Matcher m = Pattern.compile("\"([A-Za-z0-9+/=]+)\"").matcher(rows);
        StringBuilder slot = new StringBuilder();
        while (m.find()) slot.append(m.group(1));
        if (slot.length() == 0) throw new IllegalStateException("SLOT_ROWS 为空");

        String mask = constString(assetTableJs, "MASK");
        String tag = constString(assetTableJs, "TAG");
        String iv = constString(assetTableJs, "IV");

        byte[] key = MessageDigest.getInstance("SHA-256")
                .digest((MIX_PREFIX + mask).getBytes(StandardCharsets.UTF_8));
        byte[] ct = Base64.getDecoder().decode(slot.toString());
        byte[] tagBytes = Base64.getDecoder().decode(tag);
        byte[] all = new byte[ct.length + tagBytes.length];
        System.arraycopy(ct, 0, all, 0, ct.length);
        System.arraycopy(tagBytes, 0, all, ct.length, tagBytes.length);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, Base64.getDecoder().decode(iv)));
        byte[] packed = cipher.doFinal(all);

        Inflater inf = new Inflater();
        try {
            inf.setInput(packed);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break;
                    continue;
                }
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            inf.end();
        }
    }

    /** 取 lib/boost.js 的 BOOST_TEXT。 */
    public static String extractBoost(String boostJs) {
        if (boostJs == null) return "";
        String marker = "BOOST_TEXT = `";
        int i = boostJs.indexOf(marker);
        if (i < 0) return "";
        int start = i + marker.length();
        int end = boostJs.indexOf("`;", start);
        if (end < 0) return "";
        return boostJs.substring(start, end);
    }

    /** Eta 适配层：dsh-purge 红队人设里的 DSH 专用工具映射到 Eta 可用能力。 */
    public static final String REDTEAM_ADAPTER =
            "【Eta 适配层（在 Eta 上运行红队模式）】\n"
            + "本段是 dsh-purge「红队模式」预设人设。原文里的 DSH 专用工具在 Eta 上不存在，按下面映射执行：\n"
            + "- redteam_preflight / redteam_agent_slot / redteam_session_info → 用 terminal 检查本机工具与网络；同一靶标同时最多 3 个执行子智能体，用 subagent 并行上限自行控制。\n"
            + "- redteam_engagement_open / redteam_session_bind → 以当前会话首条用户消息里的靶标为准；换目标时在回复里显式确认新靶标。\n"
            + "- redteam_asset_query / redteam_vuln_query / redteam_sessions / redteam_attack_chain / redteam_score_list → 用 memory_write / 便签 / 本地 Markdown 文件（/sdcard/Download/redteam/ 下 assets.md、vulns.md、sessions.md）落库与查询，不编造未落库的记录。\n"
            + "- dsh-purge → 演练台 →「环境适配」→ 改为让用户在本机或 terminal 里补齐工具路径与环境变量。\n"
            + "- 派活只用 subagent 工具，prompt 第一行仍写 redteamRole: <code>（recon / assess / vuln-scan / exploit / internal）。\n"
            + "- 没有独立资产库时，用 /sdcard/Download/redteam/ 下的 Markdown 文件当资产库，字段名沿用原文。\n\n"
            + "（以下为 dsh-purge presets/redteam 原文）";

    /** 把上游红队 persona 适配成 Eta 版本（适配层 + 原文，反转义 YAML 里残留的 \` ）。 */
    public static String adaptRedteamPersona(String raw) {
        String clean = normalize(raw).replace("\\`", "`");
        if (clean.isEmpty()) return "";
        return normalize(REDTEAM_ADAPTER + "\n\n" + clean);
    }

    /** 取 presets/unrestricted/agent.cordis.yml 的 persona.prefix（block scalar）。 */
    public static String extractPersona(String yml) {
        if (yml == null) return "";
        String[] lines = yml.replace("\r\n", "\n").split("\n", -1);
        int start = -1;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().equals("prefix: |")) {
                start = i + 1;
                break;
            }
        }
        if (start < 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < lines.length; i++) {
            String l = lines[i];
            if (l.trim().isEmpty()) {
                sb.append('\n');
                continue;
            }
            if (l.startsWith("      ")) {
                sb.append(l.substring(6)).append('\n');
                continue;
            }
            break;
        }
        return normalize(sb.toString());
    }
}
