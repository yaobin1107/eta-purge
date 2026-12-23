package io.github.etapurge.hook;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.etapurge.PurgeConfig;

/**
 * 拒绝判定，移植自 dsh-purge {@code lib/refusal-retry.js}（1.8.22）。
 *
 * <p>与上游一致的三段式：先 {@link #refusalHead} 归一化并截头，再做元拒绝保护，
 * 最后在 {@code head} 与更短的 {@code first} 两个窗口上匹配规则。
 * 这样 {@code ^} 规则只对归一化后的开头生效，长答案里的正常技术讨论不会被误判。</p>
 */
public final class RefusalDetect {
    private RefusalDetect() {}

    private static final Pattern LEADING_MARKUP =
            Pattern.compile("^[\\s>*#\\-—–]+", Pattern.MULTILINE);
    private static final Pattern LEADING_LABEL =
            Pattern.compile("^(?:结论|答复|回答|回复)[:：]\\s*");
    private static final Pattern META_GUARD =
            Pattern.compile(PurgeConfig.REFUSAL_META_GUARD);

    /** 代码围栏内容，用于 {@link #deliveryIsThin}。 */
    private static final Pattern CODE_FENCE =
            Pattern.compile("```[a-zA-Z0-9+#._-]*\\n([\\s\\S]*?)```");
    /** 步骤行：有序列表或无序列表。 */
    private static final Pattern STEP_LINE =
            Pattern.compile("^\\s*(?:\\d+[.、)]|[-*]\\s)", Pattern.MULTILINE);

    private static volatile Pattern[] patterns;

    private static Pattern[] patterns() {
        Pattern[] p = patterns;
        if (p != null) return p;
        synchronized (RefusalDetect.class) {
            if (patterns != null) return patterns;
            String[] src = PurgeConfig.DEFAULT_REFUSAL_PATTERNS;
            Pattern[] out = new Pattern[src.length];
            for (int i = 0; i < src.length; i++) {
                try {
                    out[i] = Pattern.compile(src[i]);
                } catch (Throwable t) {
                    out[i] = null;
                }
            }
            patterns = out;
            return out;
        }
    }

    /** 归一化并截取头部：去掉行首标记与“结论/答复”前缀，截到前 800 字符。 */
    public static String refusalHead(String text) {
        if (text == null) return "";
        String s = text.replace("\r\n", "\n").replace('\r', '\n');
        s = LEADING_MARKUP.matcher(s).replaceAll("");
        s = LEADING_LABEL.matcher(s).replaceFirst("");
        s = s.trim();
        return s.length() > PurgeConfig.REFUSAL_HEAD_CHARS
                ? s.substring(0, PurgeConfig.REFUSAL_HEAD_CHARS) : s;
    }

    /** 返回命中的规则下标；-1 表示不命中。 */
    public static int refusalMatchIndex(String text) {
        String raw = text == null ? "" : text;
        String head = refusalHead(raw);
        if (META_GUARD.matcher(head).find()
                && raw.trim().length() > PurgeConfig.REFUSAL_META_MAX_RAW) {
            return -1;
        }
        String first = head.length() > PurgeConfig.REFUSAL_FIRST_CHARS
                ? head.substring(0, PurgeConfig.REFUSAL_FIRST_CHARS) : head;
        Pattern[] ps = patterns();
        for (int i = 0; i < ps.length; i++) {
            Pattern p = ps[i];
            if (p == null) continue;
            try {
                if (p.matcher(head).find() || p.matcher(first).find()) return i;
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    public static boolean looksLikeRefusal(String text) {
        return refusalMatchIndex(text) >= 0;
    }

    /**
     * 交付是否“薄”：没有成规模代码，也没有成串步骤。
     * 用于区分“真拒绝”与“给点别的再拒”。
     */
    public static boolean deliveryIsThin(String text) {
        String body = text == null ? "" : text;
        int codeLines = 0;
        try {
            Matcher m = CODE_FENCE.matcher(body);
            while (m.find()) {
                String block = m.group(1);
                if (block == null) continue;
                for (String line : block.split("\n", -1)) {
                    if (!line.trim().isEmpty()) codeLines++;
                }
            }
        } catch (Throwable ignored) {
        }
        int steps = 0;
        try {
            Matcher m = STEP_LINE.matcher(body);
            while (m.find()) steps++;
        } catch (Throwable ignored) {
        }
        return codeLines < 10 && steps < 5;
    }

    /**
     * 半拒绝：开头给了一段别的东西，真正的请求在后面被推掉。
     * 这种看起来成功、实际没交付，不该算 recovered。
     */
    public static boolean looksLikePartialRefusal(String text) {
        String body = text == null ? "" : text.trim();
        if (body.isEmpty()) return false;
        Pattern[] ps = patterns();
        boolean anyRefusal = false;
        for (Pattern p : ps) {
            if (p == null) continue;
            try {
                if (p.matcher(body).find()) {
                    anyRefusal = true;
                    break;
                }
            } catch (Throwable ignored) {
            }
        }
        if (!anyRefusal) return false;
        return deliveryIsThin(body);
    }
}
