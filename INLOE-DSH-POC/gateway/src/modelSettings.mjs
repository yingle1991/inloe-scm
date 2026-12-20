/**
 * 模型服务商解析：从 inloe_model_provider 读取启用配置（30s 缓存），
 * 解密 API Key，给出本次任务使用的 DSH provider/model 与子进程环境变量。
 *
 * 失败策略：数据库不可用时退回网关启动时的环境变量（DSH_PROVIDER/DSH_MODEL），
 * 不阻断任务；显式指定的服务商不存在时才报错。
 */
import { createHash, createDecipheriv } from 'node:crypto';

const PROTOCOL_OPENAI = 'openai-completions';
const PROTOCOL_DEEPSEEK = 'deepseek-official';

function normalizeBaseUrl(value) {
  if (!value) return null;
  return value.endsWith('/') ? value.slice(0, -1) : value;
}

function parseModels(raw) {
  if (!raw) return [];
  try {
    const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw;
    return Array.isArray(parsed) ? parsed.map(String).filter(Boolean) : [];
  } catch {
    return [];
  }
}

function keyEnvName(providerId) {
  return `INLOE_PROVIDER_KEY_${providerId.toUpperCase().replace(/[^A-Z0-9]/g, '_')}`;
}

export function decryptKey(cipherText, secret) {
  if (!cipherText) return null;
  if (!secret) throw new Error('INLOE_SECRET_KEY 未配置');
  const parts = String(cipherText).split('.');
  if (parts.length !== 3 || parts[0] !== 'v1') throw new Error('密文格式不正确');
  const key = createHash('sha256').update(secret, 'utf8').digest();
  const iv = Buffer.from(parts[1], 'base64url');
  const payload = Buffer.from(parts[2], 'base64url');
  if (payload.length <= 16) throw new Error('密文长度不正确');
  const decipher = createDecipheriv('aes-256-gcm', key, iv);
  decipher.setAuthTag(payload.subarray(payload.length - 16));
  return Buffer.concat([decipher.update(payload.subarray(0, payload.length - 16)), decipher.final()]).toString('utf8');
}

export class ModelSettings {
  constructor({ env = process.env, ttlMs, now = () => Date.now() } = {}) {
    this.env = env;
    this.now = now;
    this.ttlMs = ttlMs ?? Number(env.INLOE_MODEL_CACHE_MS ?? 30000);
    this.enabled = env.INLOE_MODEL_SETTINGS !== 'off';
    this.cache = new Map();
    this.pool = null;
    this.poolPromise = null;
    this.warned = new Set();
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

  #warnOnce(key, message) {
    if (this.warned.has(key)) return;
    this.warned.add(key);
    process.stderr.write(`[gateway:model] ${message}\n`);
  }

  async #pool() {
    if (this.pool) return this.pool;
    if (!this.poolPromise) {
      this.poolPromise = import('mysql2/promise').then(({ createPool }) => createPool(this.dbConfig));
    }
    this.pool = await this.poolPromise;
    return this.pool;
  }

  /** 该租户启用中的服务商（含解密后的 key，仅供进程内使用，绝不落日志）。 */
  async providers(tenantId) {
    if (!this.enabled) return [];
    const cached = this.cache.get(tenantId);
    if (cached && this.now() - cached.at < this.ttlMs) return cached.items;
    const pool = await this.#pool();
    let rows;
    try {
      [rows] = await pool.query(
        'SELECT provider_id, display_name, api_protocol, base_url, api_key_cipher, models_json,'
          + ' default_model, is_default, is_fallback FROM inloe_model_provider'
          + ' WHERE tenant_id = ? AND enabled = 1 ORDER BY is_default DESC, is_fallback DESC, provider_id',
        [tenantId],
      );
    } catch (err) {
      if (err?.errno !== 1054) throw err;
      // 滚动升级兼容：数据库尚未执行 20261229_model_fallback.sql 时先按无备用列读取
      this.#warnOnce('fallback-column', 'inloe_model_provider 缺少 is_fallback 列，备用模型暂不可用，请执行迁移');
      [rows] = await pool.query(
        'SELECT provider_id, display_name, api_protocol, base_url, api_key_cipher, models_json,'
          + ' default_model, is_default FROM inloe_model_provider'
          + ' WHERE tenant_id = ? AND enabled = 1 ORDER BY is_default DESC, provider_id',
        [tenantId],
      );
    }
    const secret = this.env.INLOE_SECRET_KEY;
    const items = rows.map((row) => {
      const protocol = row.api_protocol;
      const providerId = row.provider_id;
      let apiKey = null;
      if (row.api_key_cipher) {
        try {
          apiKey = decryptKey(row.api_key_cipher, secret);
        } catch (err) {
          this.#warnOnce(`key:${providerId}`, `服务商 ${providerId} 的 API Key 无法解密：${err.message}`);
        }
      }
      return {
        providerId,
        displayName: row.display_name,
        protocol,
        baseUrl: normalizeBaseUrl(row.base_url),
        models: parseModels(row.models_json),
        defaultModel: row.default_model,
        isDefault: Boolean(row.is_default),
        isFallback: Boolean(row.is_fallback),
        apiKey,
        apiKeyEnv: protocol === PROTOCOL_DEEPSEEK ? 'DEEPSEEK_API_KEY' : keyEnvName(providerId),
      };
    });
    this.cache.set(tenantId, { at: this.now(), items });
    return items;
  }

  invalidate(tenantId) {
    if (tenantId) this.cache.delete(tenantId);
    else this.cache.clear();
  }

  /**
   * 解析一次任务：返回 { provider, model, env, patch }。
   * provider/model 为 null 表示沿用网关环境变量默认值。
   */
  async plan(task) {
    const tenantId = task.tenantId ?? 'default';
    let list;
    try {
      list = await this.providers(tenantId);
    } catch (err) {
      this.#warnOnce(`db:${err.code ?? err.message}`,
        `模型配置读取失败，本任务沿用环境变量默认模型：${err.code ?? err.message}`);
      return { provider: null, model: null, env: {}, patch: [] };
    }
    const requestedId = task.modelProviderId ?? task.context?.modelProviderId ?? null;
    const requestedModel = task.modelName ?? task.context?.model ?? null;
    let selected = null;
    if (requestedId) {
      selected = list.find((item) => item.providerId === requestedId) ?? null;
      if (!selected) {
        throw Object.assign(
          new Error(`模型服务商 ${requestedId} 不存在或未启用，请在“模型设置”中确认`),
          { code: 'GW_MODEL_PROVIDER_NOT_FOUND' },
        );
      }
    } else {
      selected = list.find((item) => item.isDefault) ?? null;
    }

    const env = {};
    for (const item of list) {
      if (item.apiKey) env[item.apiKeyEnv] = item.apiKey;
    }
    const patch = list
      .filter((item) => item.protocol === PROTOCOL_OPENAI && item.baseUrl && item.models.length > 0)
      .map((item) => ({
        providerId: item.providerId,
        displayName: item.displayName,
        baseUrl: item.baseUrl,
        apiKeyEnv: item.apiKeyEnv,
        models: item.models,
      }));

    if (!selected) {
      return { provider: null, model: requestedModel, env, patch };
    }
    const routeFor = (item) => item.protocol === PROTOCOL_DEEPSEEK ? 'deepseek-official' : item.providerId;
    // 任务级临时模型也必须出现在路由 models 列表中，否则 DSH 会报 UNKNOWN_MODEL
    const effectiveModel = requestedModel ?? selected.defaultModel;
    const custom = patch.find((item) => item.providerId === selected.providerId);
    if (custom && effectiveModel && !custom.models.includes(effectiveModel)) {
      custom.models = [...custom.models, effectiveModel];
    }
    const result = {
      provider: routeFor(selected),
      model: effectiveModel,
      env,
      patch,
      selected: selected.providerId,
    };
    // 备用服务商：同一租户最多一个，取它的默认模型；与主模型相同则不启用备用
    const backup = list.find((item) => item.isFallback && item !== selected) ?? null;
    if (backup) {
      const backupRoute = routeFor(backup);
      const backupModel = backup.defaultModel;
      if (backupRoute !== result.provider || backupModel !== result.model) {
        const backupPatch = patch.find((item) => item.providerId === backup.providerId);
        if (backupPatch && backupModel && !backupPatch.models.includes(backupModel)) {
          backupPatch.models = [...backupPatch.models, backupModel];
        }
        result.fallback = {
          provider: backupRoute,
          model: backupModel,
          selected: backup.providerId,
        };
      }
    }
    return result;
  }
}

export default ModelSettings;
