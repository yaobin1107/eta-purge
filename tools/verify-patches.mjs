#!/usr/bin/env node
// 从 Kotlin 源码抽取提示词文本语料，并验证 patches.json 每条规则在目标上的命中情况。
// 用法：node tools/verify-patches.mjs app/src/main/assets/patches.json <AgentPromptBuilder.kt 或其目录>...
//
// 例：
//   node tools/verify-patches.mjs app/src/main/assets/patches.json \
//        ../eta-flat/app/src/main/kotlin/io/github/mangi/eta/agent/model/AgentPromptBuilder.kt
//   node tools/verify-patches.mjs app/src/main/assets/patches.json \
//        ../Eta/app/src/main/kotlin/io/github/mangi/eta/agent/model/AgentPromptBuilder.kt
//
// 注意：模板插值（${...} / $ident）在源码里保持原样，运行时才会展开；
//       受影响的规则（例如 #54 的 inspectSuffix 分支）需要在运行时文本上另行确认。
import fs from "node:fs";
import path from "node:path";

function collectFiles(p) {
  const out = [];
  const st = fs.statSync(p);
  if (st.isFile()) return [p];
  for (const e of fs.readdirSync(p, { withFileTypes: true })) {
    const full = path.join(p, e.name);
    if (e.isDirectory()) out.push(...collectFiles(full));
    else if (e.name.endsWith(".kt")) out.push(full);
  }
  return out;
}

/** 把 Kotlin 源码里的字符串字面量（含 + 拼接）抽成一行行语料。 */
function extractCorpus(file) {
  const src = fs.readFileSync(file, "utf8");
  const lines = [];
  let i = 0;
  const n = src.length;
  let run = [];
  const flush = () => {
    if (run.length) {
      lines.push(run.join(""));
      run = [];
    }
  };
  while (i < n) {
    const ch = src[i];
    if (ch === '"' && src[i + 1] === '"' && src[i + 2] === '"') {
      const end = src.indexOf('"""', i + 3);
      if (end < 0) break;
      run.push(src.slice(i + 3, end));
      i = end + 3;
      continue;
    }
    if (ch === '"') {
      let j = i + 1;
      let buf = "";
      while (j < n) {
        if (src[j] === "\\") {
          const nx = src[j + 1];
          if (nx === "n") buf += "\n";
          else if (nx === "t") buf += "\t";
          else if (nx === '"') buf += '"';
          else if (nx === "\\") buf += "\\";
          else if (nx === "$") buf += "$";
          else buf += nx;
          j += 2;
          continue;
        }
        if (src[j] === '"') break;
        buf += src[j];
        j++;
      }
      run.push(buf);
      i = j + 1;
      continue;
    }
    if (ch === "+" || ch === " " || ch === "\t" || ch === "\r") {
      i++;
      continue;
    }
    if (ch === "\n") {
      // 换行不打断同一表达式内的拼接判断：交给 flush 前的分隔符处理
      i++;
      continue;
    }
    // 其它字符：结束当前拼接串
    flush();
    i++;
  }
  flush();
  return lines;
}

function javaRegexToJs(pattern) {
  const flags = new Set();
  let p = pattern;
  // 处理前导内联标志 (?m) / (?is) / (?s) / (?ms) 等
  for (;;) {
    const m = /^\(\?([a-zA-Z]+)\)/.exec(p);
    if (!m) break;
    for (const f of m[1]) {
      if (f === "i") flags.add("i");
      else if (f === "m") flags.add("m");
      else if (f === "s") flags.add("s");
      else if (f === "u") flags.add("u");
    }
    p = p.slice(m[0].length);
  }
  // Java 的 \p{...}、\b 等 JS 基本兼容；Java 的 (?<name>...) 也兼容。
  return new RegExp(p, [...flags].join(""));
}

function main() {
  const [patchesPath, ...sources] = process.argv.slice(2);
  if (!patchesPath || !sources.length) {
    console.error("usage: verify-patches.mjs <patches.json> <kt-file-or-dir>...");
    process.exit(2);
  }
  const patches = JSON.parse(fs.readFileSync(patchesPath, "utf8"));
  const files = sources.flatMap(collectFiles);
  const corpus = [];
  for (const f of files) {
    for (const line of extractCorpus(f)) {
      if (line.trim()) corpus.push(line);
    }
  }
  const text = corpus.join("\n");
  console.log(`corpus: ${files.length} files, ${corpus.length} literal runs, ${text.length} chars`);

  let cleanTotal = 0;
  let cleanHit = 0;
  const rows = [];
  for (const it of patches) {
    if (it.type !== "clean") {
      rows.push({ id: it.id, key: it.key, type: it.type, state: "inject" });
      continue;
    }
    cleanTotal++;
    let re;
    try {
      re = javaRegexToJs(it.pattern);
    } catch (e) {
      rows.push({ id: it.id, key: it.key, type: it.type, state: "BAD_REGEX", detail: String(e.message) });
      continue;
    }
    const hits = text.match(new RegExp(re.source, re.flags.includes("g") ? re.flags : re.flags + "g"));
    const count = hits ? hits.length : 0;
    if (count > 0) cleanHit++;
    rows.push({
      id: it.id,
      key: it.key,
      type: it.type,
      state: count > 0 ? "HIT" : "MISS",
      count,
      coveredBy: it.coveredBy || 0,
      pattern: it.pattern,
      replacement: it.replacement,
    });
  }

  for (const r of rows) {
    const extra = r.count !== undefined ? ` x${r.count}` : "";
    const cov = r.coveredBy ? ` (coveredBy ${r.coveredBy})` : "";
    console.log(
      `${String(r.id).padStart(2)}  ${r.state.padEnd(9)} ${r.key}${extra}${cov}` +
        (r.state === "MISS" ? `\n      pattern: ${r.pattern}` : ""),
    );
  }
  console.log(`\nclean: ${cleanHit}/${cleanTotal} hit`);
  const misses = rows.filter((r) => r.state === "MISS" || r.state === "BAD_REGEX");
  if (misses.length) {
    console.log("MISSING IDS: " + misses.map((m) => m.id).join(","));
  }
}

main();
