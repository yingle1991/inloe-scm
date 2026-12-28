import { useCallback, useEffect, useState } from 'react';
import { api } from '../api/client';
import type { ManagedSection } from '../api/types';
import { IconRefresh, IconSliders } from '../components/icons';
import { Button, Card, PageHead, useToast } from '../components/ui';

const EXAMPLE = `{
  "branding": {
    "managed": true,
    "label": "品牌配置",
    "settings": [],
    "credentials": [],
    "hidden_sections": []
  }
}`;

function withoutModel(sections: Record<string, ManagedSection>): Record<string, ManagedSection> {
  const next: Record<string, ManagedSection> = {};
  for (const key of Object.keys(sections)) {
    if (key !== 'model') next[key] = sections[key];
  }
  return next;
}

export function Managed() {
  const toast = useToast();
  const [text, setText] = useState('');
  const [state, setState] = useState('');
  const [saving, setSaving] = useState(false);

  const summarize = (sections: Record<string, ManagedSection>) => {
    const keys = Object.keys(sections);
    const managedCount = keys.filter((k) => sections[k]?.managed).length;
    setState(`${keys.length} 个配置段（${managedCount} 个受管）`);
  };

  const load = useCallback(async () => {
    try {
      const data = await api<{ apps?: { inloe?: Record<string, ManagedSection> } }>('/admin/api/managed');
      const inloe = withoutModel(data.apps?.inloe || {});
      setText(JSON.stringify(inloe, null, 2));
      summarize(inloe);
    } catch (err) {
      toast('受管设置加载失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  }, [toast]);

  useEffect(() => { void load(); }, [load]);

  const save = async () => {
    let sections: unknown;
    try {
      sections = JSON.parse(text);
    } catch {
      toast('JSON 解析失败，请检查格式', 'bad');
      return;
    }
    if (typeof sections !== 'object' || sections === null || Array.isArray(sections)) {
      toast('受管设置必须是 JSON 对象（配置段名 → 配置）', 'bad');
      return;
    }
    if (Object.prototype.hasOwnProperty.call(sections, 'model')) {
      toast('模型配置已统一至 INLOE 管理端「模型配置」，请删除 model 段后保存', 'bad');
      return;
    }
    setSaving(true);
    try {
      await api('/admin/api/managed/set', { body: { app: 'inloe', sections } });
      toast('受管设置已保存，客户端下次拉取生效');
      const saved = sections as Record<string, ManagedSection>;
      setText(JSON.stringify(withoutModel(saved), null, 2));
      summarize(withoutModel(saved));
    } catch (err) {
      toast('保存失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    } finally {
      setSaving(false);
    }
  };

  return (
    <>
      <PageHead title="受管设置" desc="服务端统一下发 Inloe 配置 · 受管段客户端只读且不可自定义" />

      <Card title="模型配置已统一" icon={<IconSliders size={16} />} className="section-gap">
        <p className="note" style={{ marginTop: 0 }}>
          Inloe 插件的模型配置（模型服务商、API Key、路由）统一由{' '}
          <a href="/models" target="_blank" rel="noreferrer">INLOE 管理端 › 模型配置</a>{' '}
          维护，并自动派生下发为受管 model 段；此处不再展示或接受 model 段，避免出现两份模型配置。
        </p>
      </Card>

      <Card
        title="Inloe 受管配置（JSON）"
        icon={<IconSliders size={16} />}
        desc="每个配置段可设 managed: true 锁定为受管（客户端只读展示、禁用自定义）。除模型配置外，其他受管段（如品牌）在此维护。"
        className="section-gap"
      >
        <div className="toolbar" style={{ marginBottom: 12 }}>
          <span className="muted">{state}</span>
          <span className="sep" />
          <Button icon={<IconRefresh size={15} />} onClick={() => void load()}>重新加载</Button>
        </div>
        <textarea
          className="textarea"
          style={{ minHeight: 360, fontFamily: 'var(--mono)', fontSize: 12.5 }}
          value={text}
          spellCheck={false}
          onChange={(e) => setText(e.target.value)}
        />
        <div style={{ marginTop: 14 }}>
          <Button variant="primary" disabled={saving} onClick={() => void save()}>{saving ? '保存中…' : '保存受管设置'}</Button>
        </div>
      </Card>

      <Card title="配置示例" className="section-gap">
        <p className="note" style={{ marginTop: 0 }}>受管段（managed: true）由平台强制下发；自由段（managed: false）允许客户端覆盖。</p>
        <pre className="code-block">{EXAMPLE}</pre>
      </Card>
    </>
  );
}
