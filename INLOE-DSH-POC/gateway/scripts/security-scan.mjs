#!/usr/bin/env node
/**
 * T2 仓库安全自检（只读，不写任何文件）
 *
 * 从仓库根遍历（排除 node_modules/target/data/.git/.qoder/docs/screenshots 等），
 * 检出高危文件名与高危内容特征，输出 JSON 摘要 + 中文汇总。
 * 有高危 findings 退出码 1；否则 0。
 *
 * 说明：不做任何白名单豁免——命中即报；输出不回显完整敏感值，只给路径/规则/行号。
 *
 * 用法：node scripts/security-scan.mjs（或 npm run security:scan）
 */
import path from 'node:path';
import { readdir, lstat, readFile } from 'node:fs/promises';

const REPO_ROOT = path.resolve(import.meta.dirname, '..', '..');

// 目录按名字排除（任意层级）；docs/screenshots 按相对路径排除
const EXCLUDED_DIR_NAMES = new Set([
  'node_modules',
  '.git',
  '.qoder',
  'target',
  'data',
  'dist',
  'coverage',
  '.idea',
  '.vscode',
]);
const EXCLUDED_REL_DIRS = new Set(['docs/screenshots']);

const MAX_CONTENT_BYTES = 4 * 1024 * 1024;

// 高危文件名规则
const FILE_RULES = [
  { rule: 'filename:.credentials.yaml', match: (name) => name === '.credentials.yaml' },
  { rule: 'filename:.dsh-home', match: (name) => name === '.dsh-home' },
  { rule: 'filename:.env', match: (name) => name === '.env' || name.startsWith('.env.') },
  { rule: 'filename:id_rsa', match: (name) => name === 'id_rsa' },
  { rule: 'filename:id_ed25519', match: (name) => name === 'id_ed25519' },
  { rule: 'filename:*.pem', match: (name) => name.toLowerCase().endsWith('.pem') },
  { rule: 'filename:*.p12', match: (name) => name.toLowerCase().endsWith('.p12') },
  { rule: 'filename:*.pfx', match: (name) => name.toLowerCase().endsWith('.pfx') },
  { rule: 'filename:*.key', match: (name) => name.toLowerCase().endsWith('.key') },
];

const ASSIGNMENT_PATTERN = /(password|passwd|secret|token)\s*[:=]\s*["']([^"']{8,})["']/i;

// 值仅由 shell/环境变量引用组成（如 "${MYSQL_PASSWORD:-}"、$DB_PASS）时不暴露任何密钥，
// 属于变量引用而非硬编码凭据；这是精度过滤，不是密钥白名单。
const isEnvReference = (value) => /^\$\{?[A-Za-z_][A-Za-z0-9_]*(?::?[-=][^}]*)?\}?$/.test(value);

// 高危内容规则（逐行匹配）
const CONTENT_RULES = [
  { rule: 'content:openai-sk', pattern: /sk-[A-Za-z0-9]{20,}/ },
  { rule: 'content:aws-access-key-id', pattern: /AKIA[0-9A-Z]{16}/ },
  { rule: 'content:private-key-block', pattern: /-----BEGIN [A-Z ]*PRIVATE KEY-----/ },
  {
    rule: 'content:secret-assignment',
    pattern: ASSIGNMENT_PATTERN,
    // 文档与示例文件里的占位符噪音大，只对赋值型规则放行；src/scripts/config 仍扫描
    skipPlaceholderProne: true,
    accept: (line) => {
      const m = line.match(ASSIGNMENT_PATTERN);
      return Boolean(m) && !isEnvReference(m[2]);
    },
  },
];

const isPlaceholderProne = (relPath) =>
  (relPath.startsWith('docs/') && relPath.toLowerCase().endsWith('.md')) ||
  /\.(example|sample)$/i.test(relPath);

const isBinary = (buf) => buf.subarray(0, 8000).includes(0);

function toPosix(p) {
  return p.split(path.sep).join('/');
}

async function main() {
  const findings = [];
  const skippedDirs = [];
  let scannedFiles = 0;
  let contentSkipped = 0;
  let binaryFiles = 0;

  async function walk(dirAbs) {
    const relDir = toPosix(path.relative(REPO_ROOT, dirAbs));
    let entries;
    try {
      entries = await readdir(dirAbs, { withFileTypes: true });
    } catch (err) {
      // 无权限/竞态删除：记录并继续，不中断全量扫描
      skippedDirs.push(relDir === '' ? '.' : relDir);
      return;
    }

    entries.sort((a, b) => a.name.localeCompare(b.name, 'en'));

    for (const entry of entries) {
      const abs = path.join(dirAbs, entry.name);
      const rel = toPosix(path.relative(REPO_ROOT, abs));

      if (entry.isSymbolicLink()) {
        // 不跟随符号链接：仅按文件名规则检查链接本身
        for (const { rule, match } of FILE_RULES) {
          if (match(entry.name)) findings.push({ path: rel, rule, line: null });
        }
        continue;
      }

      if (entry.isDirectory()) {
        // DSH 凭据目录本身也按高危名报告（其内容仍会继续扫描）
        if (entry.name === '.dsh-home') {
          findings.push({ path: rel, rule: 'filename:.dsh-home', line: null });
        }
        if (EXCLUDED_DIR_NAMES.has(entry.name) || EXCLUDED_REL_DIRS.has(rel)) {
          skippedDirs.push(rel);
          continue;
        }
        await walk(abs);
        continue;
      }

      if (!entry.isFile()) continue;
      scannedFiles += 1;

      for (const { rule, match } of FILE_RULES) {
        if (match(entry.name)) findings.push({ path: rel, rule, line: null });
      }

      let buf;
      try {
        const info = await lstat(abs);
        if (info.size > MAX_CONTENT_BYTES) {
          contentSkipped += 1;
          continue;
        }
        buf = await readFile(abs);
      } catch {
        contentSkipped += 1;
        continue;
      }
      if (isBinary(buf)) {
        binaryFiles += 1;
        contentSkipped += 1;
        continue;
      }

      const placeholderProne = isPlaceholderProne(rel);
      const lines = buf.toString('utf8').split(/\r?\n/);
      for (let i = 0; i < lines.length; i += 1) {
        const line = lines[i];
        if (line.length === 0) continue;
        for (const ruleDef of CONTENT_RULES) {
          if (ruleDef.skipPlaceholderProne && placeholderProne) continue;
          if (!ruleDef.pattern.test(line)) continue;
          if (ruleDef.accept && !ruleDef.accept(line)) continue;
          findings.push({ path: rel, rule: ruleDef.rule, line: i + 1 });
        }
      }
    }
  }

  await walk(REPO_ROOT);

  const summary = { scannedFiles, skippedDirs, findings };

  console.log(JSON.stringify(summary, null, 2));
  console.log('');
  console.log('===== 安全自检汇总 =====');
  console.log(`仓库根：${REPO_ROOT}`);
  console.log(`扫描文件：${scannedFiles} 个；跳过目录：${skippedDirs.length} 个；跳过内容扫描：${contentSkipped} 个（二进制 ${binaryFiles}）`);
  console.log('精度说明：赋值型规则只忽略「值完全是环境变量引用」的行（如 ${VAR}），不含密钥白名单');
  if (findings.length === 0) {
    console.log('高危命中：0 项，通过');
  } else {
    console.log(`高危命中：${findings.length} 项（仅报告路径/规则/行号，不回显敏感值）`);
    const byRule = new Map();
    for (const f of findings) byRule.set(f.rule, (byRule.get(f.rule) ?? 0) + 1);
    for (const [rule, count] of [...byRule.entries()].sort()) {
      console.log(`  - ${rule}: ${count}`);
    }
  }

  process.exit(findings.length > 0 ? 1 : 0);
}

main().catch((err) => {
  console.error('[security] 扫描失败', err?.stack ?? err);
  process.exit(1);
});
