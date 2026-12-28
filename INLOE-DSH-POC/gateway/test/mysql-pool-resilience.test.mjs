/**
 * MySQL 连接池韧性测试（注入假连接池，不依赖真实 MySQL）：
 * 空闲回收/keepalive/连接超时配置生效；查询/事务/获取连接超时会销毁连接并快速失败。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { MySqlTaskRepository } from '../src/store/mysql.mjs';

const never = () => new Promise(() => {});

function makeConn({ hang = null } = {}) {
  const conn = {
    destroyed: 0,
    released: 0,
    rollbackCalls: 0,
    execute: hang === 'execute' ? never : async () => [[], []],
    query: hang === 'query' ? never : async () => [[], []],
    beginTransaction: hang === 'beginTransaction' ? never : async () => {},
    commit: hang === 'commit' ? never : async () => {},
    rollback: hang === 'rollback'
      ? never
      : async () => {
        conn.rollbackCalls += 1;
      },
    release: () => {
      conn.released += 1;
    },
    destroy: () => {
      conn.destroyed += 1;
    },
  };
  return conn;
}

function makeRawPool(busy, idle = []) {
  return {
    getConnection: async () => busy,
    pool: {
      _freeConnections: {
        length: idle.length,
        get: (index) => idle[index],
      },
    },
    end: async () => {},
  };
}

test('MySQL：连接池配置包含空闲回收、keepalive 与连接超时', () => {
  const repo = new MySqlTaskRepository({
    env: {
      INLOE_DB_POOL_SIZE: '5',
      INLOE_DB_MAX_IDLE: '2',
      INLOE_DB_IDLE_TIMEOUT_MS: '30000',
      INLOE_DB_QUERY_TIMEOUT_MS: '7000',
      INLOE_DB_CONNECT_TIMEOUT_MS: '8000',
      INLOE_DB_KEEPALIVE_DELAY_MS: '9000',
    },
  });
  assert.equal(repo.config.connectionLimit, 5);
  assert.equal(repo.config.maxIdle, 2);
  assert.equal(repo.config.idleTimeout, 30000);
  assert.equal(repo.config.waitForConnections, true);
  assert.equal(repo.config.connectTimeout, 8000);
  assert.equal(repo.config.enableKeepAlive, true);
  assert.equal(repo.config.keepAliveInitialDelay, 9000);
  assert.equal(repo.queryTimeoutMs, 7000);
  assert.equal(repo.connectTimeoutMs, 8000);
});

test('MySQL：maxIdle 不得等于连接上限，否则 mysql2 不会启用空闲清理', () => {
  const repo = new MySqlTaskRepository({
    env: { INLOE_DB_POOL_SIZE: '1', INLOE_DB_MAX_IDLE: '4' },
  });
  assert.equal(repo.config.connectionLimit, 1);
  assert.equal(repo.config.maxIdle, 0);
});

test('MySQL：查询超时销毁挂起连接并清理同批空闲连接', async () => {
  const busy = makeConn({ hang: 'execute' });
  const idle = [makeConn(), makeConn()];
  const repo = new MySqlTaskRepository({
    pool: makeRawPool(busy, idle),
    env: { INLOE_DB_QUERY_TIMEOUT_MS: '40', INLOE_DB_CONNECT_TIMEOUT_MS: '40' },
  });
  const started = Date.now();
  await assert.rejects(
    () => repo.listEvents('task_x'),
    (err) => err.code === 'GW_DB_TIMEOUT' && /execute/.test(err.message),
  );
  assert.ok(Date.now() - started < 500);
  assert.equal(busy.destroyed, 1);
  assert.ok(idle.every((conn) => conn.destroyed === 1), '同批空闲连接应被销毁，避免继续复用失效连接');
});

test('MySQL：事务 beginTransaction 超时后销毁连接，回滚不会再次挂起', async () => {
  const busy = makeConn({ hang: 'beginTransaction' });
  const repo = new MySqlTaskRepository({
    pool: makeRawPool(busy),
    env: { INLOE_DB_QUERY_TIMEOUT_MS: '40' },
  });
  const started = Date.now();
  await assert.rejects(
    () => repo.transition('task_x', 'AUTHORIZED'),
    (err) => err.code === 'GW_DB_TIMEOUT' && /beginTransaction/.test(err.message),
  );
  assert.ok(Date.now() - started < 500);
  assert.equal(busy.destroyed, 1);
  assert.equal(busy.rollbackCalls, 0, '已销毁连接不应再发送 rollback');
  assert.ok(busy.released >= 1, '事务收尾仍应释放连接槽位');
});

test('MySQL：获取连接超时返回 GW_DB_TIMEOUT', async () => {
  const rawPool = {
    getConnection: never,
    end: async () => {},
  };
  const repo = new MySqlTaskRepository({
    pool: rawPool,
    env: { INLOE_DB_CONNECT_TIMEOUT_MS: '40' },
  });
  const started = Date.now();
  await assert.rejects(
    () => repo.getTask('task_x'),
    (err) => err.code === 'GW_DB_TIMEOUT' && /获取连接/.test(err.message),
  );
  assert.ok(Date.now() - started < 500);
});
