import { useCallback, useEffect, useState } from 'react';
import { api } from '../api/client';
import type { ManagedSection } from '../api/types';
import { IconRefresh, IconSliders } from '../components/icons';
import { Button, Card, PageHead, useToast } from '../components/ui';

const EXAMPLE = `{
  "model": {
    "managed": true,
    "provider": "deepseek",
    "base_url": "https://api.deepseek.com",
    "api_key": "sk-...",
    "model": "deepseek-chat"
  },
  "branding": {
    "managed": false,
    "title": "Inloe"
  }
}`;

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
      const inloe = data.apps?.inloe || {};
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
    setSaving(true);
    try {
      await api('/admin/api/managed/set', { body: { app: 'inloe', sections } });
      toast('受管设置已保存，客户端下次拉取生效');
      summarize(sections as Record<string, ManagedSection>);
    } catch (err) {
      toast('保存失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    } finally {
      setSaving(false);
    }
  };

  return (
    <>
      <PageHead title="受管设置" desc="服务端统一下发 Inloe 配置 · 受管段客户端只读且不可自定义" />

      <Card
        title="Inloe 受管配置（JSON）"
        icon={<IconSliders size={16} />}
        desc="每个配置段可设 managed: true 锁定为受管（客户端只读展示、禁用自定义）。模型 API Key 由服务端分发，请勿在客户端明文留存。"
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