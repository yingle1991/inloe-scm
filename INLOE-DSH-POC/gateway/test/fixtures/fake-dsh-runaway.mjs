/**
 * 测试用假 DSH：握手与 prompt 立即应答，session/wait 永不返回，
 * 并在 prompt 后定时发送会话事件，用于验证超时/取消后的迟到帧丢弃与进程回收。
 */
let buffer = '';
process.stdin.setEncoding('utf8');
process.stdin.on('data', (chunk) => {
  buffer += chunk;
  let idx;
  while ((idx = buffer.indexOf('\n')) >= 0) {
    const line = buffer.slice(0, idx).trim();
    buffer = buffer.slice(idx + 1);
    if (!line) continue;
    let frame;
    try {
      frame = JSON.parse(line);
    } catch {
      continue;
    }
    if (frame.id == null || !frame.method) continue;
    if (frame.method === 'initialize' || frame.method === 'session/prompt') {
      process.stdout.write(`${JSON.stringify({ jsonrpc: '2.0', id: frame.id, result: {} })}\n`);
      if (frame.method === 'session/prompt') {
        const sessionId = frame.params?.sessionId;
        setTimeout(() => {
          const event = { type: 'turn/start', data: {} };
          process.stdout.write(`${JSON.stringify({ jsonrpc: '2.0', method: 'session.event', params: { sessionId, event } })}\n`);
        }, 300);
      }
    } else if (frame.method === 'shutdown') {
      process.exit(0);
    }
  }
});
