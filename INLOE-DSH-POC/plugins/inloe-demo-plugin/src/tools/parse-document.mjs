/**
 * inloe_document_parse（T1 只读）
 * 真实实现：读取存储目录中的招标文件，按页码切块并抽取条款号。
 * 输出约定：page / clause / text / hash，保证证据可定位、可复现（文档 6.3、8.1）。
 *
 * 文件沙箱：只允许读取任务 scope 白名单内的文件，且必须是存储根目录下的直接子文件；
 * 符号链接、`..`/绝对路径、超限文件一律拒绝。
 */
import { createHash } from 'node:crypto';
import path from 'node:path';
import {
  FILE_ID_PATTERN,
  LIMITS,
  assertScopeFile,
  assertScopeProject,
  readScopedBuffer,
  requireScope,
  sandboxError,
} from '../sandbox.mjs';

const STORAGE_ROOT = process.env.INLOE_STORAGE_ROOT ?? path.resolve(process.cwd(), 'data/files');

export async function parseDocument({ fileId, projectId }, ctx = {}) {
  if (!fileId) {
    const err = new Error('fileId 必填');
    err.code = 'INVALID_ARGUMENT';
    err.status = 400;
    throw err;
  }
  if (!projectId) {
    const err = new Error('projectId 必填');
    err.code = 'INVALID_ARGUMENT';
    err.status = 400;
    throw err;
  }
  if (!FILE_ID_PATTERN.test(fileId)) {
    throw sandboxError('SANDBOX_INVALID_FILE_ID', `非法文件 ID：${fileId}`, 400);
  }

  const scope = requireScope(ctx);
  if (scope) {
    assertScopeProject(scope, projectId);
    assertScopeFile(scope, fileId);
  } else if (ctx.projectId && ctx.projectId !== projectId) {
    const err = new Error(`文件与任务项目不匹配：${projectId} != ${ctx.projectId}`);
    err.code = 'PROJECT_MISMATCH';
    err.status = 403;
    throw err;
  }

  const { buffer } = await readScopedBuffer(STORAGE_ROOT, fileId, {
    maxBytes: LIMITS.maxDocumentBytes,
    nameCode: 'SANDBOX_INVALID_FILE_ID',
  });
  const raw = buffer.toString('utf8');
  const hash = createHash('sha256').update(buffer).digest('hex').slice(0, 16);

  // 页分隔符：演示文件约定使用 \f（换页符）
  const pages = raw.split('\f');
  const blocks = [];
  pages.forEach((pageText, idx) => {
    const page = idx + 1;
    for (const line of pageText.split('\n')) {
      const trimmed = line.trim();
      if (!trimmed) continue;
      const m = trimmed.match(/^(第[\d一二三四五六七八九十]+[章节条]|[\d]+(?:\.[\d]+)*)\s*(.*)$/);
      const clause = m ? m[1] : null;
      const text = m ? (m[2] || trimmed) : trimmed;
      blocks.push({ page, clause, text });
    }
  });

  return {
    documentId: fileId,
    version: 'V1.0',
    pageCount: pages.length,
    blockCount: blocks.length,
    hash,
    blocks,
  };
}
