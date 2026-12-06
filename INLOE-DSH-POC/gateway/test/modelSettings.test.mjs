import test from 'node:test';
import assert from 'node:assert/strict';
import { createCipheriv, createHash } from 'node:crypto';
import { ModelSettings, decryptKey } from '../src/modelSettings.mjs';
import { mergePatchContent, renderModelPatch, MODEL_PATCH_BEGIN, MODEL_PATCH_END } from '../src/modelPatch.mjs';

function seal(secret, plain) {
  const key = createHash('sha256').update(secret, 'utf8').digest();
  const iv = Buffer.alloc(12, 7);
  const cipher = createCipheriv('aes-256-gcm', key, iv);
  const encrypted = Buffer.concat([cipher.update(plain, 'utf8'), cipher.final(), cipher.getAuthTag()]);
  return `v1.${iv.toString('base64url')}.${encrypted.toString('base64url')}`;
}

test('decryptKey 与 Java 侧 AES-256-GCM 格式互通', () => {
  const secret = 'unit-test-secret';
  assert.equal(decryptKey(seal(secret, 'sk-demo-1234'), secret), 'sk-demo-1234');
  assert.throws(() => decryptKey(seal(secret, 'sk-demo'), 'other-secret'));
  assert.throws(() => decryptKey('v1.bad', secret));
  assert.equal(decryptKey(null, secret), null);
});

test('plan：显式服务商优先，否则取默认，均无则沿用环境变量', async () => {
  const settings = new ModelSettings({ env: {} });
  settings.providers = async () => [
    {
      providerId: 'siliconflow',
      displayName: '硅基流动',
      protocol: 'openai-completions',
      baseUrl: 'https://api.siliconflow.cn/v1',
      models: ['deepseek-ai/DeepSeek-V3'],
      defaultModel: 'deepseek-ai/DeepSeek-V3',
      isDefault: false,
      apiKey: 'sk-sf',
      apiKeyEnv: 'INLOE_PROVIDER_KEY_SILICONFLOW',
    },
    {
      providerId: 'volc',
      displayName: '火山方舟',
      protocol: 'openai-completions',
      baseUrl: 'https://ark.cn-beijing.volces.com/api/v3',
      models: ['doubao-pro'],
      defaultModel: 'doubao-pro',
      isDefault: true,
      apiKey: 'sk-volc',
      apiKeyEnv: 'INLOE_PROVIDER_KEY_VOLC',
    },
  ];

  const explicit = await settings.plan({ tenantId: 't1', context: { modelProviderId: 'siliconflow' } });
  assert.equal(explicit.provider, 'siliconflow');
  assert.equal(explicit.model, 'deepseek-ai/DeepSeek-V3');
  assert.equal(explicit.env.INLOE_PROVIDER_KEY_SILICONFLOW, 'sk-sf');
  assert.equal(explicit.patch.length, 2);

  const fallback = await settings.plan({ tenantId: 't1', context: {} });
  assert.equal(fallback.provider, 'volc');
  assert.equal(fallback.model, 'doubao-pro');

  const override = await settings.plan({ tenantId: 't1', modelProviderId: 'siliconflow', modelName: 'custom-model' });
  assert.equal(override.model, 'custom-model', '任务级 model 覆盖服务商默认');

  await assert.rejects(
    () => settings.plan({ tenantId: 't1', context: { modelProviderId: 'missing' } }),
    (err) => err.code === 'GW_MODEL_PROVIDER_NOT_FOUND',
  );
});

test('plan：官方直连映射到 deepseek-official 且写入 DEEPSEEK_API_KEY', async () => {
  const settings = new ModelSettings({ env: {} });
  settings.providers = async () => [
    {
      providerId: 'deepseek-official',
      displayName: 'DeepSeek 官方',
      protocol: 'deepseek-official',
      baseUrl: null,
      models: ['deepseek-chat'],
      defaultModel: 'deepseek-chat',
      isDefault: true,
      apiKey: 'sk-official',
      apiKeyEnv: 'DEEPSEEK_API_KEY',
    },
  ];
  const plan = await settings.plan({ tenantId: 't1' });
  assert.equal(plan.provider, 'deepseek-official');
  assert.equal(plan.env.DEEPSEEK_API_KEY, 'sk-official');
  assert.equal(plan.patch.length, 0, '官方直连不写 llm-pi-ai patch');
});

test('plan：数据库不可用时退回环境变量且不阻断任务', async () => {
  const settings = new ModelSettings({ env: {} });
  settings.providers = async () => {
    throw Object.assign(new Error('db down'), { code: 'ECONNREFUSED' });
  };
  const plan = await settings.plan({ tenantId: 't1' });
  assert.deepEqual(plan, { provider: null, model: null, env: {}, patch: [] });
});

test('modelPatch：生成 llm-pi-ai 路由并保留用户已有 patch 内容', () => {
  const block = renderModelPatch([
    {
      providerId: 'siliconflow',
      displayName: '硅基流动',
      baseUrl: 'https://api.siliconflow.cn/v1',
      apiKeyEnv: 'INLOE_PROVIDER_KEY_SILICONFLOW',
      models: ['deepseek-ai/DeepSeek-V3', 'Qwen/Qwen3-32B'],
    },
  ]);
  assert.match(block, /- id: llm-pi-ai/);
  assert.match(block, /INLOE_PROVIDER_KEY_SILICONFLOW/);
  assert.match(block, /- id: "deepseek-ai\/DeepSeek-V3"/);
  assert.match(block, /maxTokens: 65536/, '应显式下发输出上限');
  assert.match(block, /maxTokensField: max_tokens/, '第三方网关按 max_tokens 传输出上限');

  const userPatch = '- insert:\n    - id: inloe-tools\n      name: ./plugin.mjs\n';
  const merged = mergePatchContent(userPatch, block);
  assert.ok(merged.includes('inloe-tools'));
  assert.ok(merged.includes(MODEL_PATCH_BEGIN));
  assert.ok(merged.endsWith('\n'));

  const replaced = mergePatchContent(merged, block);
  assert.equal(replaced, merged, '相同内容不应重复追加');

  const removed = mergePatchContent(merged, '');
  assert.ok(!removed.includes(MODEL_PATCH_BEGIN));
  assert.ok(!removed.includes(MODEL_PATCH_END));
  assert.ok(removed.includes('inloe-tools'));
});
