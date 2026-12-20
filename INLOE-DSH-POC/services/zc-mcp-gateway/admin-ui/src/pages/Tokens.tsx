import { useCallback, useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { api } from '../api/client';
import type { MintResult, PolicyResponse, TokenRow } from '../api/types';
import { IconAudit, IconCopy, IconPlus, IconRefresh, IconToken } from '../components/icons';
import { Button, Card, Empty, Field, Modal, PageHead, Status, useConfirm, useToast } from '../components/ui';

export function Tokens() {
  const toast = useToast();
  const confirm = useConfirm();
  const navigate = useNavigate();
  const [rows, setRows] = useState<TokenRow[]>([]);
  const [roles, setRoles] = useState<string[]>([]);
  const [minted, setMinted] = useState<MintResult | null>(null);
  const [form, setForm] = useState({ role: 'ai_agent', name: '', user_name: '', user_id: '', dept: '' });

  const load = useCallback(async () => {
    try {
      const data = await api<{ tokens: TokenRow[] }>('/admin/api/tokens');
      setRows(data.tokens);
    } catch (err) {
      toast('令牌加载失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  }, [toast]);

  useEffect(() => {
    void load();
    api<PolicyResponse>('/admin/api/policy').then((p) => {
      const names = Object.keys(p.roles || {});
      setRoles(names);
      setForm((f) => ({ ...f, role: names.includes('ai_agent') ? 'ai_agent' : names[0] || '' }));
    }).catch(() => {});
  }, [load]);

  const set = (k: keyof typeof form, v: string) => setForm((p) => ({ ...p, [k]: v }));

  const mint = async () => {
    if (!form.name.trim()) { toast('请填写用途名', 'bad'); return; }
    const ok = await confirm({ title: '铸发令牌', message: `确认为角色 ${form.role} 铸发令牌「${form.name.trim()}」？`, confirmText: '铸发' });
    if (!ok) return;
    try {
      const res = await api<MintResult>('/admin/api/tokens/mint', { body: { ...form, name: form.name.trim(), user_name: form.user_name.trim(), user_id: form.user_id.trim(), dept: form.dept.trim() } });
      setMinted(res);
      setForm((f) => ({ ...f, name: '', user_name: '', user_id: '', dept: '' }));
      void load();
    } catch (err) {
      toast('铸发失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  };

  const toggle = async (t: TokenRow) => {
    const enabled = t.enabled !== false;
    if (enabled) {
      const ok = await confirm({ title: '吊销令牌', danger: true, message: `确认吊销 ${t.token_id}（${t.name}）？吊销后该令牌立即不可用。`, confirmText: '吊销' });
      if (!ok) return;
    }
    try {
      await api('/admin/api/tokens/' + (enabled ? 'revoke' : 'enable'), { body: { token_id: t.token_id } });
      toast((enabled ? '已吊销 ' : '已恢复 ') + t.token_id);
      void load();
    } catch (err) {
      toast('操作失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  };

  return (
    <>
      <PageHead title="令牌管理" desc="令牌即身份：自带角色与使用人信息，全部调用入审计" />

      <Card title="铸发新令牌" icon={<IconToken size={16} />} desc="明文令牌仅在铸发时显示一次，请立即交付使用方；库内只存 sha256 摘要。" className="section-gap">
        <div className="form-grid">
          <Field label="角色">
            <select className="select" value={form.role} onChange={(e) => set('role', e.target.value)}>
              {roles.map((r) => <option key={r}>{r}</option>)}
            </select>
          </Field>
          <Field label="用途名（必填，如 harness-prod）"><input className="input" value={form.name} placeholder="harness-prod" onChange={(e) => set('name', e.target.value)} /></Field>
          <Field label="使用人姓名（审计展示）"><input className="input" value={form.user_name} placeholder="张三" onChange={(e) => set('user_name', e.target.value)} /></Field>
          <Field label="工号/用户ID（可选）"><input className="input" value={form.user_id} onChange={(e) => set('user_id', e.target.value)} /></Field>
          <Field label="部门（可选）"><input className="input" value={form.dept} onChange={(e) => set('dept', e.target.value)} /></Field>
        </div>
        <Button variant="primary" icon={<IconPlus size={15} />} onClick={() => void mint()}>铸发令牌</Button>
      </Card>

      <div className="toolbar">
        <span className="muted">共 {rows.length} 枚（含已吊销）</span>
        <span className="sep" />
        <Button icon={<IconRefresh size={15} />} onClick={() => void load()}>刷新</Button>
      </div>

      <div className="table-wrap">
        <table>
          <thead><tr>
            <th>token_id</th><th>名称</th><th>角色</th><th>使用人</th><th>创建时间</th>
            <th>状态</th><th>今日查询/行数</th><th>最近调用</th><th>操作</th>
          </tr></thead>
          <tbody>
            {rows.length === 0 ? (
              <tr><td colSpan={9}><Empty text="暂无令牌" /></td></tr>
            ) : rows.map((t) => {
              const enabled = t.enabled !== false;
              const td = t.today || {};
              return (
                <tr key={t.token_id}>
                  <td className="mono">{t.token_id}</td>
                  <td>{t.name}</td>
                  <td>{t.role}</td>
                  <td>{t.user_name || '-'}{t.dept && <span className="muted"> / {t.dept}</span>}</td>
                  <td className="mono">{t.created_at || ''}</td>
                  <td><Status value={enabled ? '启用' : '已吊销'} kind={enabled ? 'ok' : 'bad'} /></td>
                  <td>{td.queries ?? 0} / {td.rows ?? 0}{td.blocked ? <span className="muted"> (拦截 {td.blocked})</span> : null}</td>
                  <td className="mono">{td.last_ts || '-'}</td>
                  <td>
                    <div className="actions">
                      <Button size="sm" icon={<IconAudit size={13} />} onClick={() => navigate(`/audit?token_id=${encodeURIComponent(t.token_id)}`)}>看审计</Button>
                      <Button size="sm" variant={enabled ? 'danger' : 'default'} onClick={() => void toggle(t)}>{enabled ? '吊销' : '恢复'}</Button>
                    </div>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      <Modal open={minted !== null} title={`令牌已铸发 · ${minted?.entry.token_id || ''}`} onClose={() => setMinted(null)} width={620}>
        {minted && (
          <>
            <p style={{ marginTop: 0 }}>角色 <b>{minted.entry.role}</b> · 用途 <b>{minted.entry.name}</b> · 创建 {minted.entry.created_at}</p>
            <div className="token-shown">{minted.raw_token}</div>
            <div className="warn-text">明文令牌仅显示这一次，关闭后无法再次查看；请立即复制并交付使用方（密码管理器/邮件双人送达）。</div>
            <Button variant="primary" icon={<IconCopy size={15} />} style={{ marginTop: 14 }} onClick={async () => {
              try { await navigator.clipboard.writeText(minted.raw_token); toast('已复制'); }
              catch { toast('复制失败，请手动选择', 'bad'); }
            }}>复制令牌</Button>
          </>
        )}
      </Modal>
    </>
  );
}