/**
 * 零依赖 Redis Pub/Sub 广播器（RESP2）
 * 频道：gw:task:{taskId}，消息：{ eventId, origin }
 * 发布失败不影响已提交事件；订阅方始终以 MySQL 为事实源按游标补拉。
 */
import net from 'node:net';
import tls from 'node:tls';

const CHANNEL_PREFIX = 'gw:task:';
const CONTROL_CHANNEL = 'gw:control';

export function channelFor(taskId) {
  return `${CHANNEL_PREFIX}${taskId}`;
}

function encodeCommand(args) {
  let out = `*${args.length}\r\n`;
  for (const arg of args) {
    const text = String(arg);
    out += `$${Buffer.byteLength(text)}\r\n${text}\r\n`;
  }
  return out;
}

function parseResp(buffer, offset = 0) {
  if (offset >= buffer.length) return { done: false };
  const type = String.fromCharCode(buffer[offset]);
  const lineEnd = buffer.indexOf('\r\n', offset + 1);
  if (lineEnd < 0) return { done: false };
  const line = buffer.slice(offset + 1, lineEnd).toString('utf8');

  if (type === '+') return { done: true, value: line, offset: lineEnd + 2 };
  if (type === '-') return { done: true, value: { error: line }, offset: lineEnd + 2 };
  if (type === ':') return { done: true, value: Number(line), offset: lineEnd + 2 };
  if (type === '$') {
    const len = Number(line);
    if (len === -1) return { done: true, value: null, offset: lineEnd + 2 };
    const start = lineEnd + 2;
    const end = start + len;
    if (buffer.length < end + 2) return { done: false };
    return { done: true, value: buffer.slice(start, end).toString('utf8'), offset: end + 2 };
  }
  if (type === '*') {
    const count = Number(line);
    if (count === -1) return { done: true, value: null, offset: lineEnd + 2 };
    const values = [];
    let cursor = lineEnd + 2;
    for (let i = 0; i < count; i += 1) {
      const parsed = parseResp(buffer, cursor);
      if (!parsed.done) return { done: false };
      values.push(parsed.value);
      cursor = parsed.offset;
    }
    return { done: true, value: values, offset: cursor };
  }
  return { done: false };
}

class RedisConnection {
  constructor({ url, onPush, onClose, onError }) {
    const parsed = new URL(url);
    this.host = parsed.hostname || '127.0.0.1';
    this.port = Number(parsed.port || 6379);
    this.username = parsed.username ? decodeURIComponent(parsed.username) : undefined;
    this.password = parsed.password ? decodeURIComponent(parsed.password) : undefined;
    this.db = Number((parsed.pathname || '/0').replace('/', '') || 0);
    this.secure = parsed.protocol === 'rediss:';
    this.onPush = onPush;
    this.onClose = onClose;
    this.onError = onError;
    this.socket = null;
    this.buffer = Buffer.alloc(0);
    this.pending = [];
    this.connected = false;
    this.connectPromise = null;
  }

  connect() {
    if (this.connected) return Promise.resolve();
    if (this.connectPromise) return this.connectPromise;
    this.connectPromise = new Promise((resolve, reject) => {
      const socket = this.secure
        ? tls.connect({ host: this.host, port: this.port, servername: this.host })
        : net.createConnection({ host: this.host, port: this.port });
      this.socket = socket;
      let settled = false;
      const connectTimer = setTimeout(() => {
        if (settled) return;
        settled = true;
        reject(Object.assign(new Error('Redis 连接超时'), { code: 'REDIS_TIMEOUT' }));
        socket.destroy();
      }, 5000);
      connectTimer.unref?.();

      socket.on('data', (chunk) => this.#onData(chunk));
      socket.on('error', (err) => {
        clearTimeout(connectTimer);
        this.onError?.(err);
        if (!settled) {
          settled = true;
          reject(err);
        }
      });
      socket.on('close', () => {
        clearTimeout(connectTimer);
        this.connected = false;
        this.socket = null;
        this.connectPromise = null;
        const err = Object.assign(new Error('Redis 连接已关闭'), { code: 'REDIS_CLOSED' });
        for (const p of this.pending.splice(0)) {
          clearTimeout(p.timer);
          p.reject(err);
        }
        this.onClose?.();
      });
      socket.once(this.secure ? 'secureConnect' : 'connect', async () => {
        clearTimeout(connectTimer);
        try {
          if (this.password) {
            const args = this.username ? ['AUTH', this.username, this.password] : ['AUTH', this.password];
            await this.#command(args);
          }
          if (this.db) await this.#command(['SELECT', String(this.db)]);
          this.connected = true;
          settled = true;
          resolve();
        } catch (err) {
          settled = true;
          reject(err);
          socket.destroy();
        }
      });
    });
    return this.connectPromise;
  }

  async command(args) {
    await this.connect();
    return this.#command(args);
  }

  #command(args) {
    if (!this.socket) return Promise.reject(Object.assign(new Error('Redis 未连接'), { code: 'REDIS_CLOSED' }));
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.socket?.destroy(Object.assign(new Error('Redis 命令超时'), { code: 'REDIS_TIMEOUT' }));
      }, 5000);
      timer.unref?.();
      this.pending.push({ resolve, reject, timer });
      this.socket.write(encodeCommand(args));
    });
  }

  send(args) {
    if (!this.socket) return false;
    this.socket.write(encodeCommand(args));
    return true;
  }

  #onData(chunk) {
    this.buffer = Buffer.concat([this.buffer, chunk]);
    for (;;) {
      const parsed = parseResp(this.buffer);
      if (!parsed.done) break;
      this.buffer = this.buffer.subarray(parsed.offset);
      const value = parsed.value;
      if (Array.isArray(value)) {
        this.onPush?.(value);
        continue;
      }
      const waiter = this.pending.shift();
      if (!waiter) continue;
      clearTimeout(waiter.timer);
      if (value && typeof value === 'object' && value.error) waiter.reject(new Error(value.error));
      else waiter.resolve(value);
    }
  }

  close() {
    this.socket?.destroy();
    this.socket = null;
  }
}

export class RedisBroadcaster {
  constructor({ url, instanceId = 'local', onError = null } = {}) {
    if (!url) throw new Error('RedisBroadcaster 需要 url');
    this.url = url;
    this.instanceId = instanceId;
    this.onError = onError ?? ((err) => console.error('[gateway] redis', err.code ?? err.message));
    this.handlers = new Map();
    this.controlHandlers = new Set();
    this.controlSubscribed = false;
    this.pub = null;
    this.sub = null;
    this.closed = false;
    this.reconnectTimer = null;
    this.subConnecting = null;
  }

  #report(err) {
    this.onError(err);
  }

  async #ensurePub() {
    if (this.pub?.connected) return this.pub;
    if (!this.pub) {
      this.pub = new RedisConnection({
        url: this.url,
        onError: (err) => this.#report(err),
        onClose: () => {
          this.pub = null;
        },
      });
    }
    await this.pub.connect();
    return this.pub;
  }

  async publish(taskId, payload) {
    if (this.closed) return;
    const conn = await this.#ensurePub();
    await conn.command(['PUBLISH', channelFor(taskId), JSON.stringify(payload)]);
  }

  // 跨副本控制面：审批结果/取消只发给任务持有副本；事件仍走任务频道。
  async publishControl(payload) {
    if (this.closed) return;
    const conn = await this.#ensurePub();
    await conn.command(['PUBLISH', CONTROL_CHANNEL, JSON.stringify({ ...payload, origin: this.instanceId })]);
  }

  async subscribeControl(handler) {
    this.controlHandlers.add(handler);
    const unsubscribe = () => {
      this.controlHandlers.delete(handler);
    };
    try {
      await this.#ensureSub();
    } catch (err) {
      this.#report(err);
      this.#scheduleReconnect();
      return unsubscribe;
    }
    if (!this.controlSubscribed) {
      this.sub?.send(['SUBSCRIBE', CONTROL_CHANNEL]);
      this.controlSubscribed = true;
    }
    return unsubscribe;
  }

  async ping() {
    if (this.closed) return false;
    const conn = await this.#ensurePub();
    const reply = await conn.command(['PING']);
    return reply === 'PONG';
  }

  async subscribe(taskId, handler) {
    this.handlers.set(taskId, handler);
    const unsubscribe = () => {
      this.handlers.delete(taskId);
      this.sub?.send(['UNSUBSCRIBE', channelFor(taskId)]);
    };
    try {
      await this.#ensureSub();
    } catch (err) {
      // Redis 不可用：保留 handler，连接恢复后自动补订阅；订阅方仍可从 MySQL 回放
      this.#report(err);
      this.#scheduleReconnect();
      return unsubscribe;
    }
    this.sub?.send(['SUBSCRIBE', channelFor(taskId)]);
    return unsubscribe;
  }

  async #ensureSub() {
    if (this.closed) return;
    if (this.sub?.connected) return;
    if (this.subConnecting) return this.subConnecting;
    this.subConnecting = (async () => {
      if (!this.sub) {
        this.sub = new RedisConnection({
          url: this.url,
          onPush: (frame) => this.#onPush(frame),
          onError: (err) => this.#report(err),
          onClose: () => {
            this.sub = null;
            this.subConnecting = null;
            this.controlSubscribed = false;
            this.#scheduleReconnect();
          },
        });
      }
      const conn = this.sub;
      await conn.connect();
      if (this.sub !== conn) return;
      for (const taskId of this.handlers.keys()) conn.send(['SUBSCRIBE', channelFor(taskId)]);
      if (this.controlHandlers.size > 0) {
        conn.send(['SUBSCRIBE', CONTROL_CHANNEL]);
        this.controlSubscribed = true;
      }
    })().finally(() => {
      this.subConnecting = null;
    });
    return this.subConnecting;
  }

  #onPush(frame) {
    if (frame[0] !== 'message') return;
    const channel = String(frame[1] ?? '');
    let payload = {};
    try {
      payload = JSON.parse(frame[2]);
    } catch {
      /* 非 JSON 通知忽略 */
    }
    if (payload.origin && payload.origin === this.instanceId) return;

    if (channel === CONTROL_CHANNEL) {
      for (const handler of [...this.controlHandlers]) {
        Promise.resolve(handler(payload)).catch((err) => this.#report(err));
      }
      return;
    }
    if (!channel.startsWith(CHANNEL_PREFIX)) return;
    const taskId = channel.slice(CHANNEL_PREFIX.length);
    const handler = this.handlers.get(taskId);
    if (handler) Promise.resolve(handler(payload)).catch((err) => this.#report(err));
  }

  #scheduleReconnect() {
    if (this.closed || (this.handlers.size === 0 && this.controlHandlers.size === 0) || this.reconnectTimer) return;
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      this.#ensureSub().catch((err) => {
        this.#report(err);
        this.#scheduleReconnect();
      });
    }, 1000);
    this.reconnectTimer.unref?.();
  }

  close() {
    this.closed = true;
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    this.reconnectTimer = null;
    this.sub?.close();
    this.pub?.close();
    this.sub = null;
    this.pub = null;
    this.handlers.clear();
    this.controlHandlers.clear();
    this.controlSubscribed = false;
  }
}

export default RedisBroadcaster;
