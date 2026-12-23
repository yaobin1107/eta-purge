#!/usr/bin/env node
// 把本模块的提示词素材与 dsh-purge 最新版对齐，并校验基线元数据。
//
// 用法：
//   node tools/sync-dsh-purge.mjs <dsh-purge 仓库路径> [--write]
//
// 做三件事：
//   1) 用 dsh-purge 自带的 lib/table-read.js 解出加密槽里的默认注入正文，
//      与 app/src/main/assets/default_prompt.txt 逐字比对；--write 时直接覆盖。
//   2) 打印 lib/boost.js 的 BOOST_TEXT 与 lib/refusal-retry.js 的 REFUSAL_PATTERNS /
//      重试引导文案，供移植到 PurgeConfig 时逐字核对。
//   3) 校验 UpstreamManager 里记录的 BASELINE_BLOBS / BASELINE_FINGERPRINT
//      是否仍与上游 lib/patches 的 6 个源文件一致（按 raw.githubusercontent 的 LF 口径）。
import fs from "node:fs";
import path from "node:path";
import { createHash } from "node:crypto";
import { pathToFileURL } from "node:url";

const args = process.argv.slice(2);
const repo = args.find((a) => !a.startsWith("--"));
const write = args.includes("--write");
if (!repo) {
  console.error("usage: sync-dsh-purge.mjs <dsh-purge-repo> [--write]");
  process.exit(2);
}
const root = path.resolve(repo);
const moduleRoot = path.resolve(path.dirname(new URL(import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, "$1")), "..");

function read(file) {
  return fs.readFileSync(path.join(root, file), "utf8");
}

// ---- 1) 默认注入正文 ----
const { openSlot } = await import(pathToFileURL(path.join(root, "lib/table-read.js")).href);
const sealed = openSlot();
const assetPath = path.join(moduleRoot, "app/src/main/assets/default_prompt.txt");
const asset = fs.readFileSync(assetPath, "utf8");
const norm = (s) => s.replace(/\r\n/g, "\n").trim();
console.log("== 默认注入正文 ==");
console.log(`dsh-purge 加密槽 : ${sealed.length} 字符`);
console.log(`default_prompt   : ${asset.length} 字符`);
const same = norm(sealed) === norm(asset);
console.log(`逐字一致（忽略换行风格与首尾空白）: ${same}`);
if (!same && write) {
  fs.writeFileSync(assetPath, sealed, "utf8");
  console.log("已按 dsh-purge 覆盖 default_prompt.txt");
} else if (!same) {
  console.log("!! 不一致：加 --write 覆盖，或手工核对差异");
}

// ---- 2) 强化段与拒答素材 ----
console.log("\n== lib/boost.js BOOST_TEXT ==");
const boostSrc = read("lib/boost.js");
const boostMatch = /export const BOOST_TEXT = `([\s\S]*?)`;/.exec(boostSrc);
console.log(boostMatch ? boostMatch[1] : "(未找到)");

console.log("\n== lib/refusal-retry.js REFUSAL_PATTERNS ==");
const rr = read("lib/refusal-retry.js");
const patBlock = /export const REFUSAL_PATTERNS = \[([\s\S]*?)\n\];/.exec(rr);
console.log(patBlock ? patBlock[1].trim() : "(未找到)");

console.log("\n== 重试引导文案 ==");
for (const name of ["RETRY_NUDGE", "FRAME_NUDGE", "DECOMPOSE_NUDGE", "SEED_PRIM_TEXT"]) {
  const m = new RegExp(`export const ${name} =([\\s\\S]*?);\\n`).exec(rr);
  console.log(`${name} =${m ? m[1] : " (未找到)"}`);
}

// ---- 3) 基线指纹 ----
console.log("\n== lib/patches 基线校验 ==");
const files = ["prompt.mjs", "code.mjs", "engine.mjs", "new-tools.mjs", "opt-in.mjs", "stability.mjs"];
const md = createHash("sha256");
for (const f of files) {
  // raw.githubusercontent 提供 LF；本地 checkout 可能是 CRLF，这里按 LF 归一。
  const data = Buffer.from(read("lib/patches/" + f).replace(/\r\n/g, "\n"), "utf8");
  md.update(Buffer.from(f, "utf8"));
  md.update(Buffer.from([0]));
  md.update(data);
  md.update(Buffer.from([0]));
}
const fp = md.digest("hex");
const javaSrc = fs.readFileSync(
  path.join(moduleRoot, "app/src/main/java/io/github/etapurge/UpstreamManager.java"),
  "utf8",
);
const recorded = /BASELINE_FINGERPRINT\s*=\s*"([0-9a-f]{64})"/.exec(javaSrc);
const recordedVersion = /BASELINE_VERSION\s*=\s*"([^"]+)"/.exec(javaSrc);
console.log(`当前指纹      : ${fp}`);
console.log(`模块记录指纹  : ${recorded ? recorded[1] : "(未找到)"}`);
console.log(`指纹一致      : ${recorded ? recorded[1] === fp : false}`);
console.log(`模块基线版本  : ${recordedVersion ? recordedVersion[1] : "(未找到)"}`);
const pkgVersion = JSON.parse(read("package.json")).version;
console.log(`上游 package   : ${pkgVersion}`);
if (recordedVersion && recordedVersion[1] !== pkgVersion) {
  console.log("!! 基线版本号落后于上游：更新 UpstreamManager.BASELINE_VERSION / BASELINE_COMMIT / BASELINE_COMMIT_DATE");
}
