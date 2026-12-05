/**
 * 测试客户端（UDS / TCP 双传输）
 * 沙箱环境 TCP 回环被隔离时走 Unix Domain Socket；本机与生产走 TCP。
 * 两种传输经过的都是真实 http.Server 与 SSE 响应，不绕过网关。
 */
import http from 'node:http';
import path from 'node:path';
import { tmpdir } from 'node:os';
import { unlinkSync } from 'node:fs';

export function socketPathFor(tag) {
  return path.join(tmpdir(), `inloe-${tag}-${process.pid}-${Math.random().toString(36).slice(2, 6)}.sock`);
}

export function cleanupSocket(sock) {
  try {
    unlinkSync(sock);
  } catch {
    /* 已清理 */
  }
}

const connOf = ({ socketPath, host, port }) =>
  socketPath ? { socketPath } : { host: host ?? '127.0.0.1', port };

export function request({ socketPath, host, port, method = 'GET', path: p = '/', headers = {}, body }) {
  return new Promise((resolve, reject) => {
    const data = body === undefined ? null : typeof body === 'string' ? body : JSON.stringify(body);
    const req = http.request(
      { ...connOf({ socketPath, host, port }), method, path: p, headers: { ...headers, ...(data ? { 'content-length': Buffer.byteLength(data) } : {}) } },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          const text = Buffer.concat(chunks).toString('utf8');
          let json = null;
          try {
            json = JSON.parse(text);
          } catch {
            /* 非 JSON 响应保留 text */
          }
          resolve({ status: res.statusCode, headers: res.headers, text, json });
        });
      },
    );
    req.on('error', reject);
    req.setTimeout(15000, () => req.destroy(new Error('请求超时')));
    if (data) req.write(data);
    req.end();
  });
}

/** 打开 SSE 流；返回 { req, close } */
export function openSse({ socketPath, host, port, path: p, headers = {}, onEvent, onClose }) {
  const req = http.request(
    { ...connOf({ socketPath, host, port }), method: 'GET', path: p, headers: { accept: 'text/event-stream', ...headers } },
    (res) => {
      let buf = '';
      res.setEncoding('utf8');
      res.on('data', (chunk) => {
        buf += chunk;
        let i;
        while ((i = buf.indexOf('\n\n')) >= 0) {
          const block = buf.slice(0, i);
          buf = buf.slice(i + 2);
          const dataLine = block.split('\n').find((l) => l.startsWith('data: '));
          if (!dataLine) continue;
          try {
            onEvent(JSON.parse(dataLine.slice(6)));
          } catch {
            /* 忽略非 JSON 数据块 */
          }
        }
      });
      res.on('close', () => onClose?.());
    },
  );
  req.on('error', () => {});
  req.end();
  return { req, close: () => req.destroy() };
}

export const jsonHeaders = (tenant) => ({ 'content-type': 'application/json', 'x-inloe-tenant': tenant });