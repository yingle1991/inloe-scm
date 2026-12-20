/**
 * 行业方案 Skill 维护存储：按租户/方案保存覆盖层与自定义技能。
 * - memory：测试与无 MySQL 环境
 * - mysql：生产持久化（inloe_solution_skill），与任务仓储共用数据库配置
 */
import { GatewayError } from '../errors.mjs';

function keyOf(tenantId, templateId, skillId) {
  return `${tenantId}\u0000${templateId}\u0000${skillId}`;
}

function normalizeRow(row, existing = null, now = null) {
  return {
    tenantId: row.tenantId,
    templateId: row.templateId,
    skillId: row.skillId,
    dshName: row.dshName,
    name: row.name,
    description: row.description,
    instructions: row.instructions ?? '',
    failureMessage: row.failureMessage ?? '',
    enabled: row.enabled == null ? true : Boolean(row.enabled),
    builtin: Boolean(row.builtin),
    createdBy: row.createdBy ?? existing?.createdBy ?? null,
    updatedBy: row.updatedBy ?? null,
    updatedAt: now ?? row.updatedAt ?? new Date().toISOString(),
  };
}

function snapshotRows(rows) {
  return (rows ?? []).map((row) => ({
    skillId: row.skillId,
    dshName: row.dshName,
    name: row.name,
    description: row.description,
    instructions: row.instructions ?? '',
    failureMessage: row.failureMessage ?? '',
    enabled: Boolean(row.enabled),
    builtin: Boolean(row.builtin),
    createdBy: row.createdBy ?? null,
    updatedBy: row.updatedBy ?? null,
    updatedAt: row.updatedAt ?? null,
  }));
}

function versionSummary(version) {
  return {
    id: version.id,
    action: version.action,
    actor: version.actor ?? null,
    note: version.note ?? null,
    sourceVersionId: version.sourceVersionId ?? null,
    skillCount: version.skillCount,
    createdAt: version.createdAt,
  };
}

function normalizeUsageRow(row) {
  return {
    skillId: row.skillId,
    usageCount: row.usageCount,
    lastUsedAt: row.lastUsedAt ?? null,
    lastTaskId: row.lastTaskId ?? null,
    lastAgentProfile: row.lastAgentProfile ?? null,
  };
}

function usageKey(tenantId, templateId, skillId) {
  return `${tenantId}\u0000${templateId}\u0000${skillId}`;
}

export class MemorySolutionSkillStore {
  constructor() {
    this.rows = new Map();
    this.versions = [];
    this.usage = new Map();
    this.nextVersionId = 1;
  }

  async listByTenant(tenantId) {
    return [...this.rows.values()]
      .filter((row) => row.tenantId === tenantId)
      .map((row) => ({ ...row }))
      .sort((a, b) => a.templateId.localeCompare(b.templateId)
        || Number(b.builtin) - Number(a.builtin)
        || a.skillId.localeCompare(b.skillId));
  }

  async list(tenantId, templateId) {
    return (await this.listByTenant(tenantId)).filter((row) => row.templateId === templateId);
  }

  async upsert(entry) {
    const key = keyOf(entry.tenantId, entry.templateId, entry.skillId);
    const existing = this.rows.get(key) ?? null;
    const row = normalizeRow(entry, existing, new Date().toISOString());
    this.rows.set(key, row);
    return { ...row };
  }

  async delete(tenantId, templateId, skillId) {
    return this.rows.delete(keyOf(tenantId, templateId, skillId));
  }

  async createVersion({ tenantId, templateId, action, actor = null, note = null, sourceVersionId = null, rows = [] }) {
    const record = {
      id: this.nextVersionId++,
      tenantId,
      templateId,
      action,
      actor,
      note,
      sourceVersionId,
      skillCount: rows.length,
      createdAt: new Date().toISOString(),
      snapshot: snapshotRows(rows),
    };
    this.versions.push(record);
    return versionSummary(record);
  }

  async listVersions(tenantId, templateId, limit = 20) {
    return this.versions
      .filter((version) => version.tenantId === tenantId && version.templateId === templateId)
      .sort((a, b) => b.id - a.id)
      .slice(0, limit)
      .map(versionSummary);
  }

  async getVersion(tenantId, templateId, id) {
    const version = this.versions.find(
      (item) => item.tenantId === tenantId && item.templateId === templateId && item.id === id,
    );
    if (!version) return null;
    return { ...versionSummary(version), snapshot: version.snapshot.map((row) => ({ ...row })) };
  }

  async replaceTemplate(tenantId, templateId, rows = []) {
    for (const key of [...this.rows.keys()]) {
      const row = this.rows.get(key);
      if (row.tenantId === tenantId && row.templateId === templateId) this.rows.delete(key);
    }
    const now = new Date().toISOString();
    for (const raw of rows) {
      const row = normalizeRow({ ...raw, tenantId, templateId }, null, now);
      this.rows.set(keyOf(tenantId, templateId, row.skillId), row);
    }
    return this.list(tenantId, templateId);
  }

  async recordUsage({ tenantId, templateId, skillId, taskId = null, agentProfile = null, at = null }) {
    const key = usageKey(tenantId, templateId, skillId);
    const existing = this.usage.get(key);
    const row = {
      tenantId,
      templateId,
      skillId,
      usageCount: (existing?.usageCount ?? 0) + 1,
      lastUsedAt: at ?? new Date().toISOString(),
      lastTaskId: taskId,
      lastAgentProfile: agentProfile,
    };
    this.usage.set(key, row);
    return { ...row };
  }

  async listUsage(tenantId, templateId) {
    return [...this.usage.values()]
      .filter((row) => row.tenantId === tenantId && row.templateId === templateId)
      .map(normalizeUsageRow)
      .sort((a, b) => b.usageCount - a.usageCount
        || String(b.lastUsedAt ?? '').localeCompare(String(a.lastUsedAt ?? ''))
        || a.skillId.localeCompare(b.skillId));
  }

  async close() {}
}

const toIso = (value) => {
  if (!value) return null;
  if (value instanceof Date) return value.toISOString();
  return String(value);
};

function mapMysqlRow(row) {
  return {
    tenantId: row.tenant_id,
    templateId: row.template_id,
    skillId: row.skill_id,
    dshName: row.dsh_name,
    name: row.name,
    description: row.description,
    instructions: row.instructions ?? '',
    failureMessage: row.failure_message ?? '',
    enabled: Boolean(row.enabled),
    builtin: Boolean(row.builtin),
    createdBy: row.created_by ?? null,
    updatedBy: row.updated_by ?? null,
    updatedAt: toIso(row.updated_at),
  };
}

function mapVersionRow(row, includeSnapshot = false) {
  const version = {
    id: Number(row.id),
    action: row.action,
    actor: row.actor ?? null,
    note: row.note ?? null,
    sourceVersionId: row.source_version_id == null ? null : Number(row.source_version_id),
    skillCount: Number(row.skill_count ?? 0),
    createdAt: toIso(row.created_at),
  };
  if (includeSnapshot) {
    let snapshot = row.snapshot;
    if (typeof snapshot === 'string') {
      try {
        snapshot = JSON.parse(snapshot);
      } catch {
        snapshot = [];
      }
    }
    version.snapshot = Array.isArray(snapshot) ? snapshot : [];
  }
  return version;
}

function conflictError(cause) {
  return new GatewayError('GW_SKILL_CONFLICT', 409, '同一方案下技能调用名或标识已存在，请刷新后重试');
}

export class MySqlSolutionSkillStore {
  constructor({ env = process.env } = {}) {
    this.env = env;
    this.pool = null;
    this.poolPromise = null;
    this.dbConfig = {
      host: env.INLOE_DB_HOST ?? '127.0.0.1',
      port: Number(env.INLOE_DB_PORT ?? 3306),
      user: env.INLOE_DB_USER ?? 'root',
      password: env.INLOE_DB_PASSWORD,
      database: env.INLOE_DB_NAME ?? 'inloe',
      connectionLimit: 2,
      timezone: 'Z',
      charset: 'utf8mb4',
    };
  }

  async #pool() {
    if (this.pool) return this.pool;
    if (!this.poolPromise) {
      this.poolPromise = import('mysql2/promise').then(({ createPool }) => createPool(this.dbConfig));
    }
    this.pool = await this.poolPromise;
    return this.pool;
  }

  async listByTenant(tenantId) {
    const pool = await this.#pool();
    const [rows] = await pool.query(
      'SELECT tenant_id, template_id, skill_id, dsh_name, name, description, instructions,'
        + ' failure_message, enabled, builtin, created_by, updated_by, updated_at'
        + ' FROM inloe_solution_skill WHERE tenant_id = ?'
        + ' ORDER BY template_id, builtin DESC, skill_id',
      [tenantId],
    );
    return rows.map(mapMysqlRow);
  }

  async list(tenantId, templateId) {
    const pool = await this.#pool();
    const [rows] = await pool.query(
      'SELECT tenant_id, template_id, skill_id, dsh_name, name, description, instructions,'
        + ' failure_message, enabled, builtin, created_by, updated_by, updated_at'
        + ' FROM inloe_solution_skill WHERE tenant_id = ? AND template_id = ?'
        + ' ORDER BY builtin DESC, skill_id',
      [tenantId, templateId],
    );
    return rows.map(mapMysqlRow);
  }

  async upsert(entry) {
    const pool = await this.#pool();
    try {
      await pool.query(
        'INSERT INTO inloe_solution_skill'
          + ' (tenant_id, template_id, skill_id, dsh_name, name, description, instructions,'
          + '  failure_message, enabled, builtin, created_by, updated_by)'
          + ' VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
          + ' ON DUPLICATE KEY UPDATE dsh_name = VALUES(dsh_name), name = VALUES(name),'
          + '  description = VALUES(description), instructions = VALUES(instructions),'
          + '  failure_message = VALUES(failure_message), enabled = VALUES(enabled),'
          + '  builtin = VALUES(builtin), updated_by = VALUES(updated_by),'
          + '  updated_at = CURRENT_TIMESTAMP(3)',
        [entry.tenantId, entry.templateId, entry.skillId, entry.dshName, entry.name,
          entry.description, entry.instructions ?? '', entry.failureMessage ?? '',
          entry.enabled ? 1 : 0, entry.builtin ? 1 : 0, entry.updatedBy ?? null, entry.updatedBy ?? null],
      );
    } catch (err) {
      if (err?.code === 'ER_DUP_ENTRY') throw conflictError(err);
      throw err;
    }
    const rows = await this.list(entry.tenantId, entry.templateId);
    return rows.find((row) => row.skillId === entry.skillId) ?? null;
  }

  async delete(tenantId, templateId, skillId) {
    const pool = await this.#pool();
    const [result] = await pool.query(
      'DELETE FROM inloe_solution_skill WHERE tenant_id = ? AND template_id = ? AND skill_id = ?',
      [tenantId, templateId, skillId],
    );
    return result.affectedRows > 0;
  }

  async createVersion({ tenantId, templateId, action, actor = null, note = null, sourceVersionId = null, rows = [] }) {
    const pool = await this.#pool();
    const snapshot = snapshotRows(rows);
    const [result] = await pool.query(
      'INSERT INTO inloe_solution_skill_version'
        + ' (tenant_id, template_id, action, source_version_id, actor, note, snapshot, skill_count)'
        + ' VALUES (?, ?, ?, ?, ?, ?, ?, ?)',
      [tenantId, templateId, action, sourceVersionId, actor, note,
        JSON.stringify(snapshot), snapshot.length],
    );
    const [found] = await pool.query(
      'SELECT id, tenant_id, template_id, action, source_version_id, actor, note, skill_count, created_at'
        + ' FROM inloe_solution_skill_version WHERE id = ?',
      [result.insertId],
    );
    return mapVersionRow(found[0]);
  }

  async listVersions(tenantId, templateId, limit = 20) {
    const pool = await this.#pool();
    const safeLimit = Math.max(1, Math.min(50, Number(limit) || 20));
    const [rows] = await pool.query(
      'SELECT id, tenant_id, template_id, action, source_version_id, actor, note, skill_count, created_at'
        + ' FROM inloe_solution_skill_version WHERE tenant_id = ? AND template_id = ?'
        + ' ORDER BY id DESC LIMIT ?',
      [tenantId, templateId, safeLimit],
    );
    return rows.map((row) => mapVersionRow(row));
  }

  async getVersion(tenantId, templateId, id) {
    const pool = await this.#pool();
    const [rows] = await pool.query(
      'SELECT id, tenant_id, template_id, action, source_version_id, actor, note, snapshot, skill_count, created_at'
        + ' FROM inloe_solution_skill_version WHERE tenant_id = ? AND template_id = ? AND id = ?',
      [tenantId, templateId, id],
    );
    return rows[0] ? mapVersionRow(rows[0], true) : null;
  }

  async replaceTemplate(tenantId, templateId, rows = []) {
    const pool = await this.#pool();
    const conn = await pool.getConnection();
    try {
      await conn.beginTransaction();
      await conn.query(
        'DELETE FROM inloe_solution_skill WHERE tenant_id = ? AND template_id = ?',
        [tenantId, templateId],
      );
      const snapshot = snapshotRows(rows);
      for (const row of snapshot) {
        await conn.query(
          'INSERT INTO inloe_solution_skill'
            + ' (tenant_id, template_id, skill_id, dsh_name, name, description, instructions,'
            + '  failure_message, enabled, builtin, created_by, updated_by)'
            + ' VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)',
          [tenantId, templateId, row.skillId, row.dshName, row.name, row.description,
            row.instructions ?? '', row.failureMessage ?? '', row.enabled ? 1 : 0,
            row.builtin ? 1 : 0, row.createdBy ?? null, row.updatedBy ?? null],
        );
      }
      await conn.commit();
    } catch (err) {
      await conn.rollback().catch(() => {});
      if (err?.code === 'ER_DUP_ENTRY') throw conflictError(err);
      throw err;
    } finally {
      conn.release();
    }
    return this.list(tenantId, templateId);
  }

  async recordUsage({ tenantId, templateId, skillId, taskId = null, agentProfile = null, at = null }) {
    const pool = await this.#pool();
    const usedAt = at ? new Date(at) : new Date();
    await pool.query(
      'INSERT INTO inloe_solution_skill_usage'
        + ' (tenant_id, template_id, skill_id, usage_count, last_used_at, last_task_id, last_agent_profile)'
        + ' VALUES (?, ?, ?, 1, ?, ?, ?)'
        + ' ON DUPLICATE KEY UPDATE usage_count = usage_count + 1,'
        + '  last_used_at = VALUES(last_used_at), last_task_id = VALUES(last_task_id),'
        + '  last_agent_profile = VALUES(last_agent_profile)',
      [tenantId, templateId, skillId, usedAt, taskId, agentProfile],
    );
    return { tenantId, templateId, skillId, usageCount: null, lastUsedAt: usedAt.toISOString(), lastTaskId: taskId, lastAgentProfile: agentProfile };
  }

  async listUsage(tenantId, templateId) {
    const pool = await this.#pool();
    const [rows] = await pool.query(
      'SELECT skill_id, usage_count, last_used_at, last_task_id, last_agent_profile'
        + ' FROM inloe_solution_skill_usage WHERE tenant_id = ? AND template_id = ?'
        + ' ORDER BY usage_count DESC, last_used_at DESC, skill_id',
      [tenantId, templateId],
    );
    return rows.map((row) => normalizeUsageRow({
      skillId: row.skill_id,
      usageCount: Number(row.usage_count ?? 0),
      lastUsedAt: toIso(row.last_used_at),
      lastTaskId: row.last_task_id ?? null,
      lastAgentProfile: row.last_agent_profile ?? null,
    }));
  }

  async close() {
    if (this.pool) await this.pool.end();
    this.pool = null;
    this.poolPromise = null;
  }
}

export function createSolutionSkillStore({ mode = 'memory', env = process.env } = {}) {
  if (mode === 'mysql') return new MySqlSolutionSkillStore({ env });
  if (mode === 'memory') return new MemorySolutionSkillStore();
  throw new Error(`未知的 Skill 存储模式：${mode}`);
}

export { MemorySolutionSkillStore as MemorySkillStore, MySqlSolutionSkillStore as MySqlSkillStore };
