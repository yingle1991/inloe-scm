import test from 'node:test';
import assert from 'node:assert/strict';
import { annotateEvidence, createVerifier, dedupeItems, matchText } from '../src/results/evidence.mjs';

const SOURCE = `投标人须具备市政公用工程施工总承包一级及以上资质，并具有有效的安全生产许可证。
近三年应完成 2 项污水处理工程业绩；投标保证金 80 万元。`;

test('matchText ignores whitespace, full-width punctuation and case', () => {
  assert.equal(matchText('投标保证金 ８０ 万元，'), '投标保证金80万元');
  assert.equal(matchText('ISO 9001'), 'iso9001');
});

test('verifies direct quote and merged multi-sentence quote', () => {
  const verifier = createVerifier(SOURCE);
  assert.equal(verifier.enabled, true);
  assert.equal(verifier.verify('投标人须具备市政公用工程施工总承包一级及以上资质').status, 'verified');

  // 模型把两句拼在一起，单句都在原文
  const merged = '投标人须具备市政公用工程施工总承包一级及以上资质，近三年应完成 2 项污水处理工程业绩';
  const result = verifier.verify(merged);
  assert.equal(result.status, 'verified');
  assert.equal(result.matchedBy, 'segments');
});

test('rejects fabricated quote but recovers from requirement text', () => {
  const verifier = createVerifier(SOURCE);
  assert.equal(verifier.verify('投标人须提供 ISO9001 认证').status, 'unverified');

  const annotated = annotateEvidence(
    verifier,
    { section: '', page: '', quote: '' },
    ['投标保证金 80 万元'],
  );
  assert.equal(annotated.verified, true);
  assert.equal(annotated.recovered, true);
  assert.equal(annotated.evidence.match, 'requirement');
  assert.equal(annotated.evidence.quote, '投标保证金 80 万元');
});

test('disabled verifier and short quotes never claim verified', () => {
  const disabled = createVerifier('');
  assert.equal(disabled.enabled, false);
  assert.equal(disabled.verify('任意一段文字').status, 'missing');

  const verifier = createVerifier(SOURCE);
  assert.equal(verifier.verify('资质').status, 'missing');
});

test('dedupeItems keeps insertion order and merges by normalized key', () => {
  const { items, removed } = dedupeItems(
    [
      { text: '未按格式提交', n: 1 },
      { text: '未按格式提交 ', n: 2 },
      { text: '其他风险', n: 3 },
    ],
    (item) => item.text,
    (a, b) => ({ ...a, n: a.n + b.n }),
  );
  assert.equal(removed, 1);
  assert.deepEqual(items.map((item) => item.n), [3, 3]);
});
