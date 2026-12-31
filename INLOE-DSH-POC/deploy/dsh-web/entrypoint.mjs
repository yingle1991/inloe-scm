import { spawn } from 'node:child_process';
import {
  cpSync,
  existsSync,
  mkdirSync,
  readFileSync,
  renameSync,
  rmSync,
  writeFileSync,
} from 'node:fs';
import { createServer, request as httpRequest } from 'node:http';
import { networkInterfaces } from 'node:os';
import path from 'node:path';
import { renderModelPatch } from './modelPatch.mjs';

const log = (...args) => console.log('[dsh-web]', ...args);
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const quoteYaml = (value) => JSON.stringify(String(value ?? ''));

const DSH_HOME = process.env.DSH_HOME || '/opt/dsh/.dsh-home';
const SEED_HOME = process.env.DSH_SEED_HOME || '/opt/dsh-seed-home';
const PROFILE_DIR = path.join(DSH_HOME, 'profiles', 'web');
const PATCH_FILE = path.join(PROFILE_DIR, 'cordis.patch.yml');
const API_BASE = (process.env.INLOE_API_BASE_URL || 'http://api:8080').replace(/\/$/, '');
const TENANT = process.env.INLOE_TENANT || 'tenant_001';
const DSH_BIN =
  process.env.DSH_BIN || '/opt/dsh/node_modules/@deepseek-ai/dsh/lib/bin.js';

function syncIntervalFromEnv(raw) {
  if (raw === undefined || raw === '') return 30_000;
  const value = Number(raw);
  if (value === 0) return 0;
  return Number.isFinite(value) && value >= 1000 ? Math.floor(value) : 30_000;
}

const SYNC_INTERVAL_MS = syncIntervalFromEnv(process.env.INLOE_MODEL_SYNC_INTERVAL_MS);

function resolveBindHost() {
  const configured = (process.env.DSH_BIND_HOST || '').trim();
  if (configured && configured !== '0.0.0.0' && configured !== '::' && configured !== 'auto') {
    return configured;
  }
  for (const list of Object.values(networkInterfaces())) {
    for (const item of list || []) {
      if (item.family === 'IPv4' && !item.internal) return item.address;
    }
  }
  return '127.0.0.1';
}

function seedHome() {
  mkdirSync(DSH_HOME, { recursive: true });
  if (!existsSync(path.join(PROFILE_DIR, 'package.json'))) {
    cpSync(SEED_HOME, DSH_HOME, { recursive: true, force: false, errorOnExist: false });
    log('seeded web profile into', DSH_HOME);
  }
  const seedProfile = path.join(SEED_HOME, 'profiles', 'web');
  const seedInloe = path.join(seedProfile, 'node_modules', 'inloe');
  const liveInloe = path.join(PROFILE_DIR, 'node_modules', 'inloe');
  if (existsSync(seedInloe)) {
    const seedPkg = readFileSync(path.join(seedInloe, 'package.json'), 'utf8');
    let livePkg = null;
    try {
      livePkg = readFileSync(path.join(liveInloe, 'package.json'), 'utf8');
    } catch {
      // 首次或旧 PVC 缺少插件包时由镜像内版本补齐
    }
    if (livePkg !== seedPkg) {
      rmSync(liveInloe, { recursive: true, force: true });
      mkdirSync(path.dirname(liveInloe), { recursive: true });
      cpSync(seedInloe, liveInloe, { recursive: true });
      cpSync(path.join(seedProfile, 'package.json'), path.join(PROFILE_DIR, 'package.json'));
      log('updated bundled inloe plugin in web profile');
    }
  }
  const configFile = path.join(DSH_HOME, 'inloe', 'config.json');
  if (!existsSync(configFile)) {
    mkdirSync(path.dirname(configFile), { recursive: true });
    cpSync(path.join(SEED_HOME, 'inloe', 'config.json'), configFile);
    log('seeded inloe plugin config');
  }
}

function keyEnv(providerId) {
  return `INLOE_PROVIDER_KEY_${providerId.toUpperCase().replace(/[^A-Z0-9]/g, '_')}`;
}

function providersFromManaged(section) {
  const providers = [];
  let deepseekOfficial = false;
  for (const entry of section?.settings || []) {
    if (entry?.ns === 'llm-deepseek') {
      deepseekOfficial = true;
    }
    if (entry?.ns !== 'llm-pi-ai') continue;
    for (const [providerId, profile] of Object.entries(entry?.patch?.providers || {})) {
      const models = (profile?.models || [])
        .map((model) => (typeof model === 'string' ? model : model?.id))
        .filter(Boolean);
      if (!profile?.baseURL || models.length === 0) continue;
      providers.push({
        providerId,
        displayName: profile.displayName || providerId,
        baseUrl: profile.baseURL,
        apiKeyEnv: profile.apiKeyEnv || keyEnv(providerId),
        models,
      });
    }
  }
  return { providers, deepseekOfficial };
}

function fallbackProviders() {
  const providerId = process.env.DSH_FALLBACK_PROVIDER || 'baidu';
  return [
    {
      providerId,
      displayName: process.env.DSH_FALLBACK_DISPLAY_NAME || '百度底座-27B',
      baseUrl: process.env.DSH_FALLBACK_BASE_URL || 'http://10.66.11.94:18080/apis/v1',
      apiKeyEnv: keyEnv(providerId),
      models: [process.env.DSH_FALLBACK_MODEL || 'qwen38-27b'],
    },
  ];
}

async function fetchManagedSection({ attempts = 10, announce = true } = {}) {
  const token = process.env.INLOE_INTERNAL_TOKEN_SECRET;
  if (!token) return { ok: false, reason: 'missing-internal-token' };
  const url =
    `${API_BASE}/internal/model-providers/managed?app=inloe&tenant=${encodeURIComponent(TENANT)}`;
  let lastReason = 'unknown';
  for (let attempt = 1; attempt <= attempts; attempt += 1) {
    try {
      const response = await fetch(url, {
        headers: { 'X-Internal-Token': token },
        signal: AbortSignal.timeout(3000),
      });
      if (response.ok) {
        const payload = await response.json();
        const model = payload?.sections?.model;
        if (model?.managed) {
          if (announce) log('loaded managed model config from INLOE API');
          return { ok: true, section: model };
        }
        if (announce) log('managed model section is not enabled; using fallback provider');
        return { ok: true, section: null };
      }
      lastReason = `HTTP ${response.status}`;
      if (announce) {
        log(`managed model config HTTP ${response.status} (attempt ${attempt}/${attempts})`);
      }
    } catch (error) {
      lastReason = error.message;
      if (announce) {
        log(`managed model config unavailable (attempt ${attempt}/${attempts}): ${error.message}`);
      }
    }
    if (attempt < attempts) await sleep(1200);
  }
  return { ok: false, reason: lastReason };
}

function resolveManaged(section) {
  const managed = providersFromManaged(section);
  const providers = managed.providers.length > 0 ? managed.providers : fallbackProviders();
  return {
    providers,
    deepseekOfficial: managed.deepseekOfficial,
    usedManaged: managed.providers.length > 0,
  };
}

function parseYamlScalar(raw) {
  const value = String(raw ?? '').trim();
  if (value.startsWith('"') && value.endsWith('"')) {
    try {
      return JSON.parse(value);
    } catch {
      return value.slice(1, -1);
    }
  }
  if (value.startsWith("'") && value.endsWith("'")) {
    return value.slice(1, -1).replace(/''/g, "'");
  }
  return value;
}

function readCurrentSelection() {
  let content;
  try {
    content = readFileSync(PATCH_FILE, 'utf8');
  } catch {
    return null;
  }
  let inBlock = false;
  let provider;
  let model;
  let reasoningEffort;
  for (const line of content.split(/\r?\n/)) {
    if (!inBlock) {
      if (/^-\s+id:\s*["']?agent-default-model["']?\s*$/.test(line)) {
        inBlock = true;
      }
      continue;
    }
    if (/^-\s+/.test(line)) break;
    const match = line.match(/^\s+(provider|model|reasoningEffort):\s*(.+?)\s*$/);
    if (!match) continue;
    const value = parseYamlScalar(match[2]);
    if (match[1] === 'provider') provider = value;
    else if (match[1] === 'model') model = value;
    else if (match[1] === 'reasoningEffort') reasoningEffort = value;
  }
  if (!provider || !model) return null;
  return reasoningEffort ? { provider, model, reasoningEffort } : { provider, model };
}

function selectionIsValid(selection, providers) {
  if (!selection) return false;
  const provider = providers.find((item) => item.providerId === selection.provider);
  return !!provider && provider.models.includes(selection.model);
}

function defaultKeyOf(providers) {
  const first = providers[0];
  return first ? `${first.providerId}\u0000${first.models[0]}` : '';
}

function resolveSelection(providers, { current, defaultKeyChanged, initial }) {
  const envProvider = (process.env.DSH_DEFAULT_PROVIDER || '').trim();
  const envModel = (process.env.DSH_DEFAULT_MODEL || '').trim();
  if (envProvider || envModel) {
    const provider = envProvider || providers[0].providerId;
    const profile = providers.find((item) => item.providerId === provider);
    let model = envModel;
    if (!model) {
      if (current && current.provider === provider && selectionIsValid(current, providers)) {
        model = current.model;
      } else if (profile?.models?.length) {
        model = profile.models[0];
      } else {
        model = providers[0].models[0];
      }
    }
    const selection = { provider, model };
    if (current && current.provider === provider && current.model === model && current.reasoningEffort) {
      selection.reasoningEffort = current.reasoningEffort;
    }
    return selection;
  }
  if (!initial && !defaultKeyChanged && selectionIsValid(current, providers)) {
    return current;
  }
  return { provider: providers[0].providerId, model: providers[0].models[0] };
}

function buildChildEnv(section, providers, usedManaged) {
  const env = { ...process.env };
  delete env.INLOE_INTERNAL_TOKEN_SECRET;
  for (const credential of section?.credentials || []) {
    if (
      /^[A-Za-z_][A-Za-z0-9_]*$/.test(credential?.ref || '') &&
      typeof credential.value === 'string' &&
      credential.value.length > 0
    ) {
      env[credential.ref] = credential.value;
    }
  }
  for (const provider of providers) {
    if (!env[provider.apiKeyEnv]) {
      const fallback = process.env.DSH_FALLBACK_API_KEY || (usedManaged ? '' : 'not-required');
      if (fallback) env[provider.apiKeyEnv] = fallback;
      else delete env[provider.apiKeyEnv];
    }
  }
  return env;
}

function envEquals(left, right) {
  if (!left || !right) return false;
  const keys = new Set([...Object.keys(left), ...Object.keys(right)]);
  for (const key of keys) {
    if (left[key] !== right[key]) return false;
  }
  return true;
}

function writeProfilePatch(selection, providers, deepseekOfficial, managed) {
  const blocks = [];
  blocks.push(
    '- id: inloe-backend\n  config:\n    persistGatewayToken: true\n' +
      `    gatewaySessionFile: ${quoteYaml(path.join(DSH_HOME, 'zc-gateway.session.json'))}\n`,
  );
  blocks.push(
    '- id: workspace-controller\n  config:\n' +
      `    documentsDirectory: ${quoteYaml(path.join(DSH_HOME, 'documents'))}\n`,
  );
  if (selection) {
    let block =
      '- id: agent-default-model\n  config:\n' +
      `    provider: ${quoteYaml(selection.provider)}\n` +
      `    model: ${quoteYaml(selection.model)}\n`;
    if (selection.reasoningEffort) {
      block += `    reasoningEffort: ${quoteYaml(selection.reasoningEffort)}\n`;
    }
    blocks.push(block);
  }
  if (deepseekOfficial) {
    blocks.push('- id: llm-deepseek\n  config:\n    apiKeyEnv: DEEPSEEK_API_KEY\n');
  }
  const providerBlock = renderModelPatch(providers);
  mkdirSync(PROFILE_DIR, { recursive: true });
  const content = blocks.join('') + (providerBlock ? providerBlock + '\n' : '');
  const tmp = `${PATCH_FILE}.tmp-${process.pid}`;
  writeFileSync(tmp, content, 'utf8');
  renameSync(tmp, PATCH_FILE);
  log(
    `profile patch written: providers=${providers.map((p) => p.providerId).join(',') || '-'} ` +
      `default=${selection ? `${selection.provider}/${selection.model}` : '-'} source=${managed ? 'api' : 'fallback'}`,
  );
}

function startAuthForwarder() {
  const target = new URL(API_BASE);
  const server = createServer((req, res) => {
    const upstream = httpRequest(
      {
        hostname: target.hostname,
        port: target.port || (target.protocol === 'https:' ? 443 : 80),
        path: req.url,
        method: req.method,
        headers: { ...req.headers, host: target.host },
      },
      (upstreamRes) => {
        res.writeHead(upstreamRes.statusCode || 502, upstreamRes.headers);
        upstreamRes.pipe(res);
      },
    );
    upstream.on('error', (error) => {
      log(`auth forwarder upstream error: ${error.message}`);
      if (!res.headersSent) {
        res.writeHead(502, { 'content-type': 'application/json; charset=utf-8' });
      }
      res.end(
        JSON.stringify({ error: { code: 'AUTH_UNAVAILABLE', message: '认证服务不可用，请稍后重试' } }),
      );
    });
    req.pipe(upstream);
  });
  server.on('error', (error) => {
    log(`auth forwarder listen skipped: ${error.message}`);
  });
  server.listen(18081, '127.0.0.1', () => {
    log(`auth forwarder 127.0.0.1:18081 -> ${API_BASE}`);
  });
  return server;
}

const state = {
  child: null,
  childEnv: null,
  forwarder: null,
  timer: null,
  polling: false,
  restarting: false,
  pendingEnv: null,
  shuttingDown: false,
  lastSignature: null,
  lastDefaultKey: null,
  lastPollError: null,
};

function buildChildArgs() {
  const bindHost = resolveBindHost();
  const port = process.env.INLOE_DSH_LISTEN_PORT || '3080';
  const publicUrl = process.env.DSH_WEB_PUBLIC_URL || `http://${bindHost}:${port}`;
  const args = [DSH_BIN, 'web', '--host', bindHost, '--port', port, '--no-open'];
  if (publicUrl) args.push('--public-url', publicUrl);
  for (const host of (process.env.DSH_WEB_TRUSTED_HOSTS || '').split(',').map((s) => s.trim())) {
    if (host) args.push('--trusted-host', host);
  }
  return { bindHost, port, publicUrl, args };
}

function startChild(env) {
  state.childEnv = env;
  const { bindHost, port, publicUrl, args } = buildChildArgs();
  log(`starting dsh web on ${bindHost}:${port} (public ${publicUrl})`);
  const child = spawn(process.execPath, args, { env, stdio: 'inherit' });
  state.child = child;
  child.on('exit', (code, signal) => {
    log(`dsh web exited code=${code} signal=${signal}`);
    if (state.child === child) state.child = null;
    if (state.shuttingDown) {
      process.exit(0);
    }
    if (state.restarting) {
      const nextEnv = state.pendingEnv || state.childEnv;
      state.pendingEnv = null;
      state.restarting = false;
      log('starting dsh web with updated environment');
      startChild(nextEnv);
      return;
    }
    clearTimeout(state.timer);
    state.forwarder?.close();
    process.exit(code ?? 1);
  });
}

function restartChild(env) {
  if (state.shuttingDown) return;
  if (state.restarting) {
    state.pendingEnv = env;
    return;
  }
  if (!state.child) {
    startChild(env);
    return;
  }
  state.restarting = true;
  state.pendingEnv = env;
  log('restarting dsh web to apply managed model environment changes');
  const child = state.child;
  try {
    child.kill('SIGTERM');
  } catch {
    // 子进程可能已退出，exit 回调会触发重启
  }
  const forceKill = setTimeout(() => {
    try {
      child.kill('SIGKILL');
    } catch {
      // 已退出
    }
  }, 15_000);
  forceKill.unref();
}

function modelConfigSignature(providers, deepseekOfficial, usedManaged) {
  return JSON.stringify({ providers, deepseekOfficial, usedManaged });
}

function schedulePoll() {
  if (state.shuttingDown || SYNC_INTERVAL_MS === 0) return;
  clearTimeout(state.timer);
  state.timer = setTimeout(() => {
    void pollManagedModels();
  }, SYNC_INTERVAL_MS);
}

async function pollManagedModels() {
  if (state.polling || state.shuttingDown) {
    schedulePoll();
    return;
  }
  state.polling = true;
  try {
    const result = await fetchManagedSection({ attempts: 1, announce: false });
    if (!result.ok) {
      if (state.lastPollError !== result.reason) {
        state.lastPollError = result.reason;
        log(`managed model config sync skipped (${result.reason}); keeping current config`);
      }
      return;
    }
    if (state.lastPollError !== null) {
      state.lastPollError = null;
      log('managed model config sync recovered');
    }
    const section = result.section;
    const resolved = resolveManaged(section);
    const signature = modelConfigSignature(
      resolved.providers,
      resolved.deepseekOfficial,
      resolved.usedManaged,
    );
    const defaultKey = defaultKeyOf(resolved.providers);
    const desiredEnv = buildChildEnv(section, resolved.providers, resolved.usedManaged);
    const patchChanged = signature !== state.lastSignature;
    const envChanged = !envEquals(state.childEnv, desiredEnv);

    if (patchChanged) {
      const current = readCurrentSelection();
      const selection = resolveSelection(resolved.providers, {
        current,
        defaultKeyChanged: defaultKey !== state.lastDefaultKey,
        initial: false,
      });
      writeProfilePatch(
        selection,
        resolved.providers,
        resolved.deepseekOfficial,
        resolved.usedManaged,
      );
      state.lastSignature = signature;
      state.lastDefaultKey = defaultKey;
      log('managed model config changed; hot reloading profile patch');
    }
    if (envChanged) {
      log('managed model credentials or environment changed');
      restartChild(desiredEnv);
    }
  } catch (error) {
    log(`managed model sync failed: ${error.message}`);
  } finally {
    state.polling = false;
    schedulePoll();
  }
}

async function main() {
  seedHome();
  const initial = await fetchManagedSection({ attempts: 10, announce: true });
  const initialSection = initial.ok ? initial.section : null;
  const resolved = resolveManaged(initialSection);
  const current = readCurrentSelection();
  const selection = resolveSelection(resolved.providers, {
    current,
    defaultKeyChanged: false,
    initial: true,
  });
  writeProfilePatch(
    selection,
    resolved.providers,
    resolved.deepseekOfficial,
    resolved.usedManaged,
  );
  state.lastSignature = modelConfigSignature(
    resolved.providers,
    resolved.deepseekOfficial,
    resolved.usedManaged,
  );
  state.lastDefaultKey = defaultKeyOf(resolved.providers);

  const childEnv = buildChildEnv(initialSection, resolved.providers, resolved.usedManaged);
  state.forwarder = startAuthForwarder();
  startChild(childEnv);
  if (SYNC_INTERVAL_MS > 0) {
    log(`model config sync enabled every ${Math.round(SYNC_INTERVAL_MS / 1000)}s`);
  } else {
    log('model config sync disabled');
  }
  schedulePoll();

  const shutdown = (signal) => {
    if (state.shuttingDown) return;
    state.shuttingDown = true;
    clearTimeout(state.timer);
    if (state.child) {
      try {
        state.child.kill(signal);
      } catch {
        // 子进程已退出
      }
    }
    state.forwarder?.close();
    if (!state.child) process.exit(0);
  };
  process.on('SIGTERM', () => shutdown('SIGTERM'));
  process.on('SIGINT', () => shutdown('SIGINT'));
}

main().catch((error) => {
  console.error('[dsh-web] fatal:', error);
  process.exit(1);
});
