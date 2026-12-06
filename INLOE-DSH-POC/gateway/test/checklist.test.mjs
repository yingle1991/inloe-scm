import test from 'node:test';
import assert from 'node:assert/strict';
import { MAX_CHECKLIST_ITEMS, normalizeChecklistInput } from '../src/checklist.mjs';

test('normalizes checklist snapshot and trims fields', () => {
  const checklist = normalizeChecklistInput({
    profileId: ' ann_default ',
    version: 3,
    items: [
      { itemId: 'ani_1', group: ' 禁止情形 ', clause: ' 1.4.3（1） ', content: ' 利害关系 ', consequence: ' 禁止投标 ' },
      { itemId: 'ani_2', content: '缺少公章' },
    ],
  });
  assert.equal(checklist.profileId, 'ann_default');
  assert.equal(checklist.version, 3);
  assert.equal(checklist.items.length, 2);
  assert.equal(checklist.items[0].group, '禁止情形');
  assert.equal(checklist.items[1].group, '默认分组');
});

test('returns null when checklist is absent', () => {
  assert.equal(normalizeChecklistInput(null), null);
  assert.equal(normalizeChecklistInput(undefined), null);
});

test('rejects empty, duplicate and illegal item ids', () => {
  assert.throws(() => normalizeChecklistInput({ items: [] }), /不能为空/);
  assert.throws(
    () => normalizeChecklistInput({ items: [
      { itemId: 'ani_1', content: 'a' },
      { itemId: 'ani_1', content: 'b' },
    ] }),
    /重复/,
  );
  assert.throws(
    () => normalizeChecklistInput({ items: [{ itemId: 'ani 1', content: 'a' }] }),
    /非法/,
  );
  assert.throws(
    () => normalizeChecklistInput({ items: [{ itemId: 'ani_1' }] }),
    /缺少/,
  );
});

test('rejects oversized checklist and bad version', () => {
  const items = Array.from({ length: MAX_CHECKLIST_ITEMS + 1 }, (_, i) => ({
    itemId: `ani_${i}`,
    content: '条目',
  }));
  assert.throws(() => normalizeChecklistInput({ items }), /超过上限/);
  assert.throws(
    () => normalizeChecklistInput({ version: 0, items: [{ itemId: 'ani_1', content: 'a' }] }),
    /version/,
  );
});
