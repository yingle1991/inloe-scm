import { randomUUID } from 'node:crypto';
import { assertTransition, isTerminal } from '../stateMachine.mjs';
import { GatewayError } from '../errors.mjs';
import { eventIdFor } from '../events.mjs';

const parseJson = (value) => {
  if (value == null) return null;
  if (typeof value !== 'string') return value;
  try {
    return JSON.parse(value);
  } catch {
    return value;
  }
};

const CONNECTION_LOST_CODES = new Set([
  'ECONNREFUSED',
  'ECONNRESET',
  'ETIMEDOUT',
  'ENOTFOUND',
  'EHOSTUNREACH',
  'EPIPE',
  'PROTOCOL_CONNECTION_LOST',
]);

function positiveInt(value, fallback) {
  const n = Number(value);
  return Number.isInteger(n) && n > 0 ? n : fallback;
}

function dbTimeoutError(stage, timeoutMs) {
  return Object.assign(new Error(`数据库操作超时（${stage}，${timeoutMs}ms）`), {
    code: 'GW_DB_TIMEOUT',
  });
}

const toIso = (value) => {
  if (!value) return null;
  if (value instanceof Date) return value.toISOString();
  const text = String(value);
  const normalized = /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}/.test(text) ? `${text.replace(' ', 'T')}Z` : text;
  const date = new Date(normalized);
  return Number.isNaN(date.getTime()) ? null : date.toISOString();
};

const toSqlDate = (value) => {
  if (!value) return null;
  const date = value instanceof Date ? value : new Date(value);
  if (Number.isNaN(date.getTime())) return null;
  return date.toISOString().slice(0, 23).replace('T', ' ');
};

function mapTask(row) {
  return {
    taskId: row.task_id,
    tenantId: row.tenant_id,
    orgId: row.org_id ?? null,
    projectId: row.project_id,
    taskType: row.task_type,
    agentProfile: row.agent_profile,
    clientRequestId: row.client_request_id,
    createdBy: row.created_by ?? null,
    state: row.state,
    stateChangedAt: toIso(row.state_changed_at),
    approvalRequired: Boolean(row.approval_required),
    toolAllowlist: parseJson(row.tool_allowlist) ?? [],
    knowledgeScope: row.knowledge_scope,
    modelProviderId: row.model_provider_id ?? null,
    modelName: row.model_name ?? null,
    deadlineAt: toIso(row.deadline_at),
    timeoutAt: toIso(row.timeout_at),
    approvalTimeoutAt: toIso(row.approval_timeout_at),
    toolCallCount: row.tool_call_count,
    input: parseJson(row.input) ?? {},
    result: parseJson(row.result),
    errorCode: row.error_code,
    sessionRef: row.session_ref,
    ownerInstanceId: row.owner_instance_id ?? null,
    ownerHeartbeatAt: toIso(row.owner_heartbeat_at),
    approvals: [],
    createdAt: toIso(row.created_at),
  };
}

function mapApproval(row) {
  const approval = {
    approvalId: row.approval_id,
    tool: row.tool_name,
    level: row.approval_level,
    reason: row.reason_text ?? row.reason,
    requestedAt: toIso(row.requested_at),
    resolved: row.status !== 'PENDING',
  };
  if (approval.resolved) {
    approval.decision = row.decision;
    approval.reviewerId = row.reviewer_id;
    approval.resolvedAt = toIso(row.resolved_at);
  }
  return approval;
}

function mapEvent(row) {
  return {
    eventId: row.event_id,
    taskId: row.task_id,
    seq: Number(row.seq),
    type: row.type,
    at: toIso(row.at),
    payload: parseJson(row.payload) ?? {},
  };
}

function mapExecution(row) {
  return {
    executionId: row.execution_id,
    taskId: row.task_id,
    sessionRef: row.session_ref,
    runtime: row.runtime,
    pid: row.pid,
    startedAt: toIso(row.started_at),
    endedAt: toIso(row.ended_at),
    exitCode: row.exit_code,
    cancelRequestedAt: toIso(row.cancel_requested_at),
    processExitedAt: toIso(row.process_exited_at),
  };
}

export class MySqlTaskRepository {
  constructor({ env = process.env, now = () => new Date(), pool = null } = {}) {
    this.now = now;
    this.pool = pool;
    this.wrappedPool = null;
    this.poolPromise = null;
    const connectionLimit = positiveInt(env.INLOE_DB_POOL_SIZE, 10);
    const maxIdle = Math.min(
      positiveInt(env.INLOE_DB_MAX_IDLE, 2),
      Math.max(0, connectionLimit - 1),
    );
    this.queryTimeoutMs = positiveInt(env.INLOE_DB_QUERY_TIMEOUT_MS, 10000);
    this.connectTimeoutMs = positiveInt(env.INLOE_DB_CONNECT_TIMEOUT_MS, 10000);
    this.config = {
      host: env.INLOE_DB_HOST ?? '127.0.0.1',
      port: Number(env.INLOE_DB_PORT ?? 3306),
      user: env.INLOE_DB_USER ?? 'root',
      password: env.INLOE_DB_PASSWORD,
      database: env.INLOE_DB_NAME ?? 'inloe',
      connectionLimit,
      maxIdle,
      idleTimeout: positiveInt(env.INLOE_DB_IDLE_TIMEOUT_MS, 60000),
      waitForConnections: true,
      connectTimeout: this.connectTimeoutMs,
      enableKeepAlive: true,
      keepAliveInitialDelay: positiveInt(env.INLOE_DB_KEEPALIVE_DELAY_MS, 10000),
      timezone: 'Z',
      charset: 'utf8mb4',
    };
  }

  async #pool() {
    if (this.wrappedPool) return this.wrappedPool;
    if (!this.poolPromise) {
      this.poolPromise = this.pool
        ? Promise.resolve(this.pool)
        : import('mysql2/promise').then(({ createPool }) => createPool(this.config));
    }
    this.pool = await this.poolPromise;
    this.wrappedPool = this.#wrapPool(this.pool);
    return this.wrappedPool;
  }

  #discardConnection(conn) {
    if (!conn) return;
    try {
      if (typeof conn.destroy === 'function') conn.destroy();
      else if (typeof conn.release === 'function') conn.release();
    } catch {
      /* 连接已失效时销毁失败无需继续抛出 */
    }
  }

  // mysql2 空闲队列是内部 RingQueue；超时恢复时尽量清掉同批可能失效的空闲连接
  #discardIdleConnections(rawPool) {
    const free = rawPool?.pool?._freeConnections;
    if (!free || typeof free.length !== 'number' || typeof free.get !== 'function') return;
    const connections = [];
    for (let i = 0; i < free.length; i += 1) {
      const conn = free.get(i);
      if (conn) connections.push(conn);
    }
    for (const conn of connections) this.#discardConnection(conn);
  }

  #acquire(rawPool) {
    if (typeof rawPool?.getConnection !== 'function') return Promise.resolve(rawPool);
    return new Promise((resolve, reject) => {
      let settled = false;
      const timer = setTimeout(() => {
        if (settled) return;
        settled = true;
        reject(dbTimeoutError('获取连接', this.connectTimeoutMs));
      }, this.connectTimeoutMs);
      timer.unref?.();
      let pending;
      try {
        pending = rawPool.getConnection();
      } catch (err) {
        clearTimeout(timer);
        settled = true;
        reject(err);
        return;
      }
      Promise.resolve(pending).then(
        (conn) => {
          clearTimeout(timer);
          if (settled) {
            try {
              conn?.release?.();
            } catch {
              /* 已超时放弃的排队连接直接归还 */
            }
            return;
          }
          settled = true;
          resolve(conn);
        },
        (err) => {
          clearTimeout(timer);
          if (settled) return;
          settled = true;
          reject(err);
        },
      );
    });
  }

  #runCommand(conn, thunk, rawPool, stage) {
    return new Promise((resolve, reject) => {
      let settled = false;
      const timer = setTimeout(() => {
        if (settled) return;
        settled = true;
        this.#discardConnection(conn);
        this.#discardIdleConnections(rawPool);
        reject(dbTimeoutError(stage, this.queryTimeoutMs));
      }, this.queryTimeoutMs);
      timer.unref?.();
      Promise.resolve()
        .then(thunk)
        .then(
          (result) => {
            if (settled) return;
            settled = true;
            clearTimeout(timer);
            resolve(result);
          },
          (err) => {
            if (settled) return;
            settled = true;
            clearTimeout(timer);
            if (err?.fatal || CONNECTION_LOST_CODES.has(err?.code)) {
              this.#discardConnection(conn);
            }
            reject(err);
          },
        );
    });
  }

  #wrapConnection(rawConn, rawPool) {
    const repository = this;
    let dead = false;
    const run = (stage, thunk) => {
      if (dead) {
        return Promise.reject(Object.assign(new Error('数据库连接已失效'), { code: 'PROTOCOL_CONNECTION_LOST' }));
      }
      return repository.#runCommand(rawConn, thunk, rawPool, stage).catch((err) => {
        if (err?.code === 'GW_DB_TIMEOUT' || err?.fatal || CONNECTION_LOST_CODES.has(err?.code)) dead = true;
        throw err;
      });
    };
    return {
      execute: (sql, params) => run('execute', () => rawConn.execute(sql, params)),
      query: (sql, params) => run('query', () => rawConn.query(sql, params)),
      beginTransaction: () => run('beginTransaction', () => rawConn.beginTransaction()),
      commit: () => run('commit', () => rawConn.commit()),
      rollback: () => run('rollback', () => rawConn.rollback()),
      release: () => {
        try {
          rawConn.release?.();
        } catch {
          /* 释放失败不影响调用方收口 */
        }
      },
      destroy: () => {
        dead = true;
        repository.#discardConnection(rawConn);
      },
    };
  }

  #wrapPool(rawPool) {
    const repository = this;
    return {
      async execute(sql, params) {
        const conn = await repository.#acquire(rawPool);
        try {
          return await repository.#runCommand(conn, () => conn.execute(sql, params), rawPool, 'execute');
        } finally {
          try {
            conn.release?.();
          } catch {
            /* 释放失败不影响调用方收口 */
          }
        }
      },
      async query(sql, params) {
        const conn = await repository.#acquire(rawPool);
        try {
          return await repository.#runCommand(conn, () => conn.query(sql, params), rawPool, 'query');
        } finally {
          try {
            conn.release?.();
          } catch {
            /* 释放失败不影响调用方收口 */
          }
        }
      },
      async getConnection() {
        const conn = await repository.#acquire(rawPool);
        return repository.#wrapConnection(conn, rawPool);
      },
      end: () => rawPool.end?.(),
    };
  }

  // 调用方必须已锁定 gw_task 行，保证同一任务事件串行分配 seq
  async #appendEventTx(conn, taskId, type, payload, at = this.now().toISOString()) {
    const [rows] = await conn.execute(
      'SELECT COALESCE(MAX(seq), 0) AS maxSeq FROM gw_task_event WHERE task_id = ?',
      [taskId],
    );
    const seq = Number(rows[0].maxSeq) + 1;
    const event = {
      eventId: eventIdFor(taskId, seq),
      taskId,
      seq,
      type,
      at,
      payload: payload ?? {},
    };
    await conn.execute(
      'INSERT INTO gw_task_event (event_id, task_id, seq, type, payload, at) VALUES (?, ?, ?, ?, ?, ?)',
      [event.eventId, taskId, seq, type, JSON.stringify(event.payload), toSqlDate(at)],
    );
    return event;
  }

  // 连接/池通用读取：事务内复用当前连接，避免持锁事务再向连接池借连接导致自锁
  async #loadTask(executor, taskId) {
    const [rows] = await executor.execute('SELECT * FROM gw_task WHERE task_id = ?', [taskId]);
    if (rows.length === 0) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
    const task = mapTask(rows[0]);
    const [approvals] = await executor.execute(
      'SELECT * FROM gw_task_approval WHERE task_id = ? ORDER BY requested_at ASC, approval_id ASC',
      [taskId],
    );
    task.approvals = approvals.map(mapApproval);
    return task;
  }

  async createTask(task) {
    const pool = await this.#pool();
    const conn = await pool.getConnection();
    let duplicate = null;
    try {
      await conn.beginTransaction();
      await conn.execute(
        `INSERT INTO gw_task
          (task_id, tenant_id, org_id, project_id, task_type, agent_profile, client_request_id, created_by, state,
           state_changed_at, approval_required, tool_allowlist, knowledge_scope, model_provider_id,
           model_name, deadline_at,
           timeout_at, approval_timeout_at, tool_call_count, input, result, error_code, session_ref,
           owner_instance_id, owner_heartbeat_at, version)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)`,
        [
          task.taskId,
          task.tenantId,
          task.orgId ?? null,
          task.projectId,
          task.taskType,
          task.agentProfile,
          task.clientRequestId ?? null,
          task.createdBy ?? null,
          task.state,
          toSqlDate(task.stateChangedAt),
          task.approvalRequired ? 1 : 0,
          JSON.stringify(task.toolAllowlist ?? []),
          task.knowledgeScope,
          task.modelProviderId ?? null,
          task.modelName ?? null,
          toSqlDate(task.deadlineAt),
          toSqlDate(task.timeoutAt),
          toSqlDate(task.approvalTimeoutAt),
          task.toolCallCount ?? 0,
          JSON.stringify(task.input ?? {}),
          task.result == null ? null : JSON.stringify(task.result),
          task.errorCode ?? null,
          task.sessionRef ?? null,
          task.ownerInstanceId ?? null,
          toSqlDate(task.ownerHeartbeatAt),
        ],
      );
      const event = await this.#appendEventTx(
        conn,
        task.taskId,
        'TASK_STATE_CHANGED',
        { from: null, to: task.state },
        task.stateChangedAt,
      );
      await conn.commit();
      return { task: await this.#loadTask(conn, task.taskId), replayed: false, events: [event] };
    } catch (err) {
      await conn.rollback().catch(() => {});
      if (err.code === 'ER_DUP_ENTRY' && task.clientRequestId) duplicate = err;
      else throw err;
    } finally {
      conn.release();
    }
    // 并发同幂等键：胜者提交前可能短暂不可见，释放连接后重试读取已有任务
    for (let attempt = 0; attempt < 3; attempt += 1) {
      const existing = await this.findByRequestId(task.tenantId, task.clientRequestId);
      if (existing) return { task: existing, replayed: true, events: [] };
      await new Promise((resolve) => setTimeout(resolve, 20));
    }
    throw duplicate;
  }

  async getTask(taskId) {
    const pool = await this.#pool();
    return this.#loadTask(pool, taskId);
  }

  async findByRequestId(tenantId, clientRequestId) {
    if (!clientRequestId) return null;
    const pool = await this.#pool();
    const [rows] = await pool.execute(
      'SELECT task_id FROM gw_task WHERE tenant_id = ? AND client_request_id = ? LIMIT 1',
      [tenantId, clientRequestId],
    );
    return rows.length ? this.getTask(rows[0].task_id) : null;
  }

  async transition(taskId, to, patch = {}) {
    const pool = await this.#pool();
    const conn = await pool.getConnection();
    try {
      await conn.beginTransaction();
      const [rows] = await conn.execute('SELECT * FROM gw_task WHERE task_id = ? FOR UPDATE', [taskId]);
      if (rows.length === 0) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
      const current = mapTask(rows[0]);
      if (isTerminal(current.state) && current.state === to) {
        await conn.commit();
        return { task: await this.#loadTask(conn, taskId), from: current.state, skipped: true, events: [] };
      }
      assertTransition(current.state, to);

      const next = { ...current, ...patch, state: to, stateChangedAt: this.now().toISOString() };
      const [result] = await conn.execute(
        `UPDATE gw_task
            SET state = ?, state_changed_at = ?, error_code = ?, session_ref = ?, timeout_at = ?,
                approval_timeout_at = ?, tool_call_count = ?, result = ?, deadline_at = ?, version = version + 1
          WHERE task_id = ? AND version = ?`,
        [
          to,
          toSqlDate(next.stateChangedAt),
          next.errorCode ?? null,
          next.sessionRef ?? null,
          toSqlDate(next.timeoutAt),
          toSqlDate(next.approvalTimeoutAt),
          next.toolCallCount ?? 0,
          next.result == null ? null : JSON.stringify(next.result),
          toSqlDate(next.deadlineAt),
          taskId,
          rows[0].version,
        ],
      );
      if (result.affectedRows !== 1) {
        throw new GatewayError('GW_STATE_CONFLICT', 409, `任务状态已被并发修改：${taskId}`);
      }
      const event = await this.#appendEventTx(conn, taskId, 'TASK_STATE_CHANGED', { from: current.state, to }, next.stateChangedAt);
      await conn.commit();
      return { task: await this.#loadTask(conn, taskId), from: current.state, skipped: false, events: [event] };
    } catch (err) {
      await conn.rollback().catch(() => {});
      throw err;
    } finally {
      conn.release();
    }
  }

  async setResult(taskId, result) {
    const pool = await this.#pool();
    const conn = await pool.getConnection();
    try {
      await conn.beginTransaction();
      const [rows] = await conn.execute('SELECT * FROM gw_task WHERE task_id = ? FOR UPDATE', [taskId]);
      if (rows.length === 0) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
      const current = mapTask(rows[0]);
      if (isTerminal(current.state)) {
        await conn.commit();
        return { task: await this.#loadTask(conn, taskId), from: current.state, skipped: true, events: [] };
      }
      const failed = result?.status === 'failed';
      const to = failed ? 'FAILED' : 'COMPLETED';
      assertTransition(current.state, to);
      const errorCode = failed ? (result.errorCode ?? 'AGENT_RESULT_FAILED') : null;
      const at = this.now().toISOString();
      const [updated] = await conn.execute(
        `UPDATE gw_task
            SET state = ?, state_changed_at = ?, result = ?, error_code = ?, version = version + 1
          WHERE task_id = ? AND version = ?`,
        [to, toSqlDate(at), JSON.stringify(result), errorCode, taskId, rows[0].version],
      );
      if (updated.affectedRows !== 1) {
        throw new GatewayError('GW_STATE_CONFLICT', 409, `任务状态已被并发修改：${taskId}`);
      }
      const events = [
        await this.#appendEventTx(conn, taskId, 'TASK_STATE_CHANGED', { from: current.state, to }, at),
        await this.#appendEventTx(conn, taskId, 'RESULT_READY', result, at),
      ];
      await conn.commit();
      return { task: await this.#loadTask(conn, taskId), from: current.state, skipped: false, events };
    } catch (err) {
      await conn.rollback().catch(() => {});
      throw err;
    } finally {
      conn.release();
    }
  }

  async setSessionRef(taskId, sessionRef) {
    const pool = await this.#pool();
    const [result] = await pool.execute('UPDATE gw_task SET session_ref = ? WHERE task_id = ?', [sessionRef, taskId]);
    if (result.affectedRows === 0) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
    return this.getTask(taskId);
  }

  async setTimeoutAt(taskId, timeoutAt) {
    const pool = await this.#pool();
    const [result] = await pool.execute('UPDATE gw_task SET timeout_at = ? WHERE task_id = ?', [
      toSqlDate(timeoutAt),
      taskId,
    ]);
    if (result.affectedRows === 0) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
    return this.getTask(taskId);
  }

  async setApprovalTimeoutAt(taskId, approvalTimeoutAt) {
    const pool = await this.#pool();
    const [result] = await pool.execute('UPDATE gw_task SET approval_timeout_at = ? WHERE task_id = ?', [
      toSqlDate(approvalTimeoutAt),
      taskId,
    ]);
    if (result.affectedRows === 0) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
    return this.getTask(taskId);
  }

  async recordAudit({ tenantId, actor, actorType, action, object, detail } = {}) {
    const pool = await this.#pool();
    const auditId = `aud_${randomUUID().replace(/-/g, '').slice(0, 22)}`;
    await pool.execute(
      `INSERT INTO sys_audit_log (audit_id, tenant_id, actor, actor_type, action, object, detail)
       VALUES (?, ?, ?, ?, ?, ?, ?)`,
      [
        auditId,
        tenantId,
        actor ?? 'SYSTEM',
        actorType ?? 'SYSTEM',
        action,
        object,
        detail == null ? null : JSON.stringify(detail),
      ],
    );
    return auditId;
  }

  async incrementToolCall(taskId) {
    const pool = await this.#pool();
    const [result] = await pool.execute(
      'UPDATE gw_task SET tool_call_count = tool_call_count + 1 WHERE task_id = ?',
      [taskId],
    );
    if (result.affectedRows === 0) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
    const [rows] = await pool.execute('SELECT tool_call_count FROM gw_task WHERE task_id = ?', [taskId]);
    return rows[0].tool_call_count;
  }

  async addApproval(taskId, approval) {
    const pool = await this.#pool();
    const conn = await pool.getConnection();
    try {
      await conn.beginTransaction();
      const [tasks] = await conn.execute('SELECT state FROM gw_task WHERE task_id = ? FOR UPDATE', [taskId]);
      if (tasks.length === 0) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
      if (isTerminal(tasks[0].state)) {
        throw new GatewayError('GW_TASK_TERMINAL', 409, `任务已进入终态 ${tasks[0].state}，拒绝新的审批请求`);
      }
      const requestedAt = approval.requestedAt ?? this.now().toISOString();
      await conn.execute(
        `INSERT INTO gw_task_approval
          (approval_id, task_id, tool_name, approval_level, reason, status, requested_at, version)
         VALUES (?, ?, ?, ?, ?, 'PENDING', ?, 0)`,
        [approval.approvalId, taskId, approval.tool, approval.level, approval.reason, toSqlDate(requestedAt)],
      );
      const stored = {
        approvalId: approval.approvalId,
        tool: approval.tool,
        level: approval.level,
        reason: approval.reason,
        requestedAt,
        resolved: false,
      };
      const event = await this.#appendEventTx(conn, taskId, 'APPROVAL_REQUIRED', stored, requestedAt);
      await conn.commit();
      return { approval: stored, events: [event] };
    } catch (err) {
      await conn.rollback().catch(() => {});
      throw err;
    } finally {
      conn.release();
    }
  }

  async resolveApproval(taskId, { approvalId, decision, reviewerId, reason }) {
    const pool = await this.#pool();
    const conn = await pool.getConnection();
    try {
      await conn.beginTransaction();
      // 先锁任务行再锁审批行，与 addApproval/transition 的加锁顺序一致，避免并发死锁
      const [tasks] = await conn.execute('SELECT state FROM gw_task WHERE task_id = ? FOR UPDATE', [taskId]);
      if (tasks.length === 0) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
      const [rows] = await conn.execute(
        'SELECT * FROM gw_task_approval WHERE approval_id = ? AND task_id = ? FOR UPDATE',
        [approvalId, taskId],
      );
      if (rows.length === 0) throw new GatewayError('GW_APPROVAL_NOT_FOUND', 404, `审批不存在：${approvalId}`);
      const current = rows[0];
      if (current.status !== 'PENDING') {
        await conn.commit();
        return { approval: mapApproval(current), replayed: true, events: [] };
      }
      if (isTerminal(tasks[0].state)) {
        throw new GatewayError('GW_TASK_TERMINAL', 409, `任务已进入终态 ${tasks[0].state}，拒绝迟到的审批`);
      }
      const status = decision === 'approve' ? 'APPROVED' : 'REJECTED';
      const reviewer = reviewerId ?? 'unknown';
      const reasonText = reason ?? '';
      const resolvedAt = this.now().toISOString();
      await conn.execute(
        `UPDATE gw_task_approval
            SET status = ?, decision = ?, reviewer_id = ?, reason_text = ?, resolved_at = ?, version = version + 1
          WHERE approval_id = ? AND task_id = ?`,
        [status, decision, reviewer, reasonText, toSqlDate(resolvedAt), approvalId, taskId],
      );
      const event = await this.#appendEventTx(conn, taskId, 'APPROVAL_RESOLVED', {
        approvalId,
        decision,
        reviewerId: reviewer,
        reason: reasonText,
      }, resolvedAt);
      await conn.commit();
      return {
        approval: mapApproval({
          ...current,
          status,
          decision,
          reviewer_id: reviewer,
          reason_text: reasonText,
          resolved_at: resolvedAt,
        }),
        replayed: false,
        events: [event],
      };
    } catch (err) {
      await conn.rollback().catch(() => {});
      throw err;
    } finally {
      conn.release();
    }
  }

  async appendEvent(taskId, { type, payload = {}, at } = {}) {
    const pool = await this.#pool();
    for (let attempt = 0; attempt < 2; attempt += 1) {
      const conn = await pool.getConnection();
      try {
        await conn.beginTransaction();
        // 锁任务行，串行分配同一任务的 seq；唯一键 (task_id, seq) 兜底冲突重试一次
        const [tasks] = await conn.execute('SELECT version FROM gw_task WHERE task_id = ? FOR UPDATE', [taskId]);
        if (tasks.length === 0) throw new GatewayError('GW_TASK_NOT_FOUND', 404, `任务不存在：${taskId}`);
        const event = await this.#appendEventTx(conn, taskId, type, payload, at ?? this.now().toISOString());
        await conn.commit();
        return event;
      } catch (err) {
        await conn.rollback().catch(() => {});
        if (err.code === 'ER_DUP_ENTRY' && attempt === 0) continue;
        throw err;
      } finally {
        conn.release();
      }
    }
    throw new GatewayError('GW_EVENT_SEQ_CONFLICT', 409, `事件 seq 分配冲突：${taskId}`);
  }

  async listEvents(taskId, { afterSeq = 0, limit } = {}) {
    const pool = await this.#pool();
    const sql = `SELECT * FROM gw_task_event WHERE task_id = ? AND seq > ? ORDER BY seq ASC${
      limit ? ' LIMIT ?' : ''
    }`;
    const params = limit ? [taskId, afterSeq, Number(limit)] : [taskId, afterSeq];
    const [rows] = await pool.execute(sql, params);
    return rows.map(mapEvent);
  }

  async lastEventSeq(taskId) {
    const pool = await this.#pool();
    const [rows] = await pool.execute(
      'SELECT COALESCE(MAX(seq), 0) AS maxSeq FROM gw_task_event WHERE task_id = ?',
      [taskId],
    );
    return Number(rows[0].maxSeq);
  }

  async getEvent(taskId, eventId) {
    const pool = await this.#pool();
    const [rows] = await pool.execute(
      'SELECT * FROM gw_task_event WHERE task_id = ? AND event_id = ? LIMIT 1',
      [taskId, eventId],
    );
    return rows.length ? mapEvent(rows[0]) : null;
  }

  async list({ tenantId, projectId } = {}) {
    const pool = await this.#pool();
    const where = [];
    const params = [];
    if (tenantId) {
      where.push('tenant_id = ?');
      params.push(tenantId);
    }
    if (projectId) {
      where.push('project_id = ?');
      params.push(projectId);
    }
    const [rows] = await pool.execute(
      `SELECT * FROM gw_task${where.length ? ` WHERE ${where.join(' AND ')}` : ''} ORDER BY created_at DESC`,
      params,
    );
    return rows.map(mapTask);
  }

  async listApprovals({
    tenantId,
    projectId = null,
    taskId = null,
    status = 'PENDING',
    excludeCreator = null,
    requestedAfter = null,
    after = null,
    limit = 20,
  } = {}) {
    const pool = await this.#pool();
    const where = ['t.tenant_id = ?', 'a.status = ?'];
    const params = [tenantId, status];
    if (projectId) {
      where.push('t.project_id = ?');
      params.push(projectId);
    }
    if (taskId) {
      where.push('a.task_id = ?');
      params.push(taskId);
    }
    if (excludeCreator) {
      where.push('(t.created_by IS NULL OR t.created_by <> ?)');
      params.push(excludeCreator);
    }
    if (requestedAfter) {
      where.push('a.requested_at > ?');
      params.push(toSqlDate(requestedAfter));
    }
    if (after) {
      where.push('(a.requested_at > ? OR (a.requested_at = ? AND a.approval_id > ?))');
      const at = toSqlDate(after.requestedAt);
      params.push(at, at, after.approvalId);
    }
    params.push(Number(limit) + 1);
    const [rows] = await pool.execute(
      `SELECT a.approval_id, a.task_id, a.tool_name, a.approval_level, a.reason,
              a.requested_at, t.project_id, t.task_type, t.state AS task_state, t.created_by
         FROM gw_task_approval a
         JOIN gw_task t ON t.task_id = a.task_id
        WHERE ${where.join(' AND ')}
        ORDER BY a.requested_at ASC, a.approval_id ASC
        LIMIT ?`,
      params,
    );
    const hasMore = rows.length > limit;
    const page = hasMore ? rows.slice(0, limit) : rows;
    return {
      items: page.map((row) => ({
        approvalId: row.approval_id,
        taskId: row.task_id,
        projectId: row.project_id,
        taskType: row.task_type,
        taskState: row.task_state,
        tool: row.tool_name,
        level: row.approval_level,
        reason: row.reason ?? null,
        requestedAt: toIso(row.requested_at),
        createdBy: row.created_by ?? null,
      })),
      hasMore,
    };
  }

  async countActive(tenantId) {
    const pool = await this.#pool();
    const states = ['AUTHORIZED', 'QUEUED', 'RUNNING', 'WAITING_APPROVAL'];
    const [rows] = await pool.execute(
      `SELECT COUNT(*) AS count FROM gw_task WHERE tenant_id = ? AND state IN (${states.map(() => '?').join(',')})`,
      [tenantId, ...states],
    );
    return Number(rows[0].count);
  }

  async listUnfinished() {
    const pool = await this.#pool();
    const states = ['AUTHORIZED', 'QUEUED', 'RUNNING', 'WAITING_APPROVAL'];
    const [rows] = await pool.query(
      `SELECT * FROM gw_task WHERE state IN (${states.map(() => '?').join(',')}) ORDER BY created_at ASC`,
      states,
    );
    const tasks = rows.map(mapTask);
    if (tasks.length === 0) return tasks;
    const [approvals] = await pool.query(
      `SELECT * FROM gw_task_approval WHERE task_id IN (${tasks.map(() => '?').join(',')})
        ORDER BY requested_at ASC, approval_id ASC`,
      tasks.map((t) => t.taskId),
    );
    const byTask = new Map(tasks.map((t) => [t.taskId, t]));
    for (const row of approvals) byTask.get(row.task_id)?.approvals.push(mapApproval(row));
    return tasks;
  }

  // 原子认领：无主、自持或心跳过期的任务才可认领，避免滚动发布时副本互抢
  async claimTask(taskId, instanceId, { at = this.now().toISOString(), staleBefore = null } = {}) {
    const pool = await this.#pool();
    const stale = staleBefore ?? new Date(Date.parse(at) - 30000).toISOString();
    const [result] = await pool.execute(
      `UPDATE gw_task
          SET owner_instance_id = ?, owner_heartbeat_at = ?
        WHERE task_id = ?
          AND state IN ('AUTHORIZED', 'QUEUED', 'RUNNING', 'WAITING_APPROVAL')
          AND (owner_instance_id IS NULL OR owner_instance_id = ? OR owner_heartbeat_at IS NULL OR owner_heartbeat_at < ?)`,
      [instanceId, toSqlDate(at), taskId, instanceId, toSqlDate(stale)],
    );
    return result.affectedRows === 1;
  }

  async touchTaskOwners(instanceId, at = this.now().toISOString()) {
    const pool = await this.#pool();
    const [result] = await pool.execute(
      `UPDATE gw_task
          SET owner_heartbeat_at = ?
        WHERE owner_instance_id = ?
          AND state IN ('AUTHORIZED', 'QUEUED', 'RUNNING', 'WAITING_APPROVAL')`,
      [toSqlDate(at), instanceId],
    );
    return result.affectedRows;
  }

  async ping() {
    const pool = await this.#pool();
    const [rows] = await pool.query('SELECT 1 AS ok');
    return rows[0]?.ok === 1;
  }

  async startExecution({ executionId, taskId, sessionRef = null, runtime, pid = null, startedAt }) {
    const pool = await this.#pool();
    await pool.execute(
      `INSERT INTO gw_task_execution (execution_id, task_id, session_ref, runtime, pid, started_at)
       VALUES (?, ?, ?, ?, ?, ?)`,
      [executionId, taskId, sessionRef, runtime, pid, toSqlDate(startedAt ?? this.now().toISOString())],
    );
    return { executionId, taskId, sessionRef, runtime, pid, startedAt };
  }

  async finishExecution(executionId, { endedAt, exitCode = null, cancelRequestedAt = null, processExitedAt } = {}) {
    const pool = await this.#pool();
    const at = endedAt ?? this.now().toISOString();
    await pool.execute(
      `UPDATE gw_task_execution
          SET ended_at = ?, exit_code = ?,
              cancel_requested_at = COALESCE(cancel_requested_at, ?),
              process_exited_at = ?
        WHERE execution_id = ?`,
      [toSqlDate(at), exitCode, toSqlDate(cancelRequestedAt), toSqlDate(processExitedAt ?? at), executionId],
    );
    return executionId;
  }

  // 重启后无法确认原进程仍在执行：统一按异常退出关闭，避免留下“运行中”假象。
  // 多副本恢复只关闭本副本接管任务对应的执行记录，不能碰其他副本仍在运行的任务。
  async closeOpenExecutions(at = this.now().toISOString(), { taskIds = null } = {}) {
    const pool = await this.#pool();
    if (taskIds && taskIds.length === 0) return 0;
    const where = taskIds ? ` AND task_id IN (${taskIds.map(() => '?').join(',')})` : '';
    const params = [toSqlDate(at), toSqlDate(at), ...(taskIds ?? [])];
    const [result] = await pool.execute(
      `UPDATE gw_task_execution SET ended_at = ?, exit_code = -1, process_exited_at = ?
        WHERE ended_at IS NULL${where}`,
      params,
    );
    return result.affectedRows;
  }

  async markCancelRequested(executionId, at = this.now().toISOString()) {
    const pool = await this.#pool();
    await pool.execute(
      `UPDATE gw_task_execution
          SET cancel_requested_at = COALESCE(cancel_requested_at, ?)
        WHERE execution_id = ?`,
      [toSqlDate(at), executionId],
    );
    return executionId;
  }

  async markProcessExited(executionId, { at = this.now().toISOString(), exitCode = null } = {}) {
    const pool = await this.#pool();
    await pool.execute(
      `UPDATE gw_task_execution
          SET process_exited_at = COALESCE(process_exited_at, ?),
              exit_code = COALESCE(exit_code, ?)
        WHERE execution_id = ?`,
      [toSqlDate(at), exitCode, executionId],
    );
    return executionId;
  }

  async getExecution(executionId) {
    const pool = await this.#pool();
    const [rows] = await pool.execute('SELECT * FROM gw_task_execution WHERE execution_id = ?', [executionId]);
    return rows.length ? mapExecution(rows[0]) : null;
  }

  async close() {
    if (this.pool) {
      const pool = this.pool;
      this.pool = null;
      this.wrappedPool = null;
      this.poolPromise = null;
      if (typeof pool.end === 'function') await pool.end();
    }
  }
}

export default MySqlTaskRepository;
