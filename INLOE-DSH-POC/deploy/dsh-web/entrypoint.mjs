import { spawn } from 'node:child_process';
import {
  cpSync,
  existsSync,
  mkdirSync,
  readFileSync,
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

async function fetchManagedSection() {
  const token = process.env.INLOE_INTERNAL_TOKEN_SECRET;
  if (!token) return null;
  const url =
    `${API_BASE}/internal/model-providers/managed?app=inloe&tenant=${encodeURIComponent(TENANT)}`;
  for (let attempt = 1; attempt <= 10; attempt += 1) {
    try {
      const response = await fetch(url, {
        headers: { 'X-Internal-Token': token },
        signal: AbortSignal.timeout(3000),
      });
      if (response.ok) {
        const payload = await response.json();
        const model = payload?.sections?.model;
        if (model?.managed) {
          log('loaded managed model config from INLOE API');
          return model;
        }
        log('managed model section is not enabled; using fallback provider');
        return null;
      }
      log(`managed model config HTTP ${response.status} (attempt ${attempt}/10)`);
    } catch (error) {
      log(`managed model config unavailable (attempt ${attempt}/10): ${error.message}`);
    }
    await sleep(1200);
  }
  return null;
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
    blocks.push(
      '- id: agent-default-model\n  config:\n' +
        `    provider: ${quoteYaml(selection.provider)}\n` +
        `    model: ${quoteYaml(selection.model)}\n`,
    );
  }
  if (deepseekOfficial) {
    blocks.push('- id: llm-deepseek\n  config:\n    apiKeyEnv: DEEPSEEK_API_KEY\n');
  }
  const providerBlock = renderModelPatch(providers);
  mkdirSync(PROFILE_DIR, { recursive: true });
  writeFileSync(PATCH_FILE, blocks.join('') + (providerBlock ? providerBlock + '\n' : ''), 'utf8');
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

async function main() {
  seedHome();
  const managedSection = await fetchManagedSection();
  const managed = providersFromManaged(managedSection);
  const providers = managed.providers.length > 0 ? managed.providers : fallbackProviders();
  const usedManaged = managed.providers.length > 0;
  const selection = {
    provider: process.env.DSH_DEFAULT_PROVIDER || providers[0].providerId,
    model: process.env.DSH_DEFAULT_MODEL || providers[0].models[0],
  };
  writeProfilePatch(selection, providers, managed.deepseekOfficial, usedManaged);

  const childEnv = { ...process.env };
  delete childEnv.INLOE_INTERNAL_TOKEN_SECRET;
  for (const credential of managedSection?.credentials || []) {
    if (
      /^[A-Za-z_][A-Za-z0-9_]*$/.test(credential?.ref || '') &&
      typeof credential.value === 'string' &&
      credential.value.length > 0
    ) {
      childEnv[credential.ref] = credential.value;
    }
  }
  for (const provider of providers) {
    if (!childEnv[provider.apiKeyEnv]) {
      childEnv[provider.apiKeyEnv] =
        process.env.DSH_FALLBACK_API_KEY || (usedManaged ? '' : 'not-required');
      if (!childEnv[provider.apiKeyEnv]) delete childEnv[provider.apiKeyEnv];
    }
  }

  const forwarder = startAuthForwarder();
  const bindHost = resolveBindHost();
  const port = process.env.INLOE_DSH_LISTEN_PORT || '3080';
  const publicUrl = process.env.DSH_WEB_PUBLIC_URL || `http://${bindHost}:${port}`;
  const args = [DSH_BIN, 'web', '--host', bindHost, '--port', port, '--no-open'];
  if (publicUrl) args.push('--public-url', publicUrl);
  for (const host of (process.env.DSH_WEB_TRUSTED_HOSTS || '').split(',').map((s) => s.trim())) {
    if (host) args.push('--trusted-host', host);
  }
  log(`starting dsh web on ${bindHost}:${port} (public ${publicUrl})`);
  const child = spawn(process.execPath, args, { env: childEnv, stdio: 'inherit' });
  const shutdown = (signal) => {
    child.kill(signal);
    forwarder.close();
  };
  process.on('SIGTERM', () => shutdown('SIGTERM'));
  process.on('SIGINT', () => shutdown('SIGINT'));
  child.on('exit', (code, signal) => {
    log(`dsh web exited code=${code} signal=${signal}`);
    forwarder.close();
    process.exit(code ?? 1);
  });
}

main().catch((error) => {
  console.error('[dsh-web] fatal:', error);
  process.exit(1);
});
