import { useCallback, useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { api } from '../api/client';
import type { AuditEntry, AuditResponse } from '../api/types';
import { IconAudit, IconCopy, IconDownload, IconSearch } from '../components/icons';
import { Button, Card, Empty, Modal, PageHead, Status, useToast } from '../components/ui';

interface Filters { days: string; status: string; tool: string; role: string; token_id: string; trace: string; }
const DEFAULT: Filters = { days: '1', status: '', tool: '', role: '', token_id: '', trace: '' };
const PROCUREMENT_TOOLS = ['supplier_search', 'supplier_profile', 'deal_query', 'quote_query', 'procurement_summary'];
const ROLES = ['analyst', 'ai_agent', 'business_user', 'auditor', 'guest'];

function qs(f: Filters): string {
  const p = new URLSearchParams();
  p.set('days', f.days);
  for (const k of ['status', 'tool', 'role', 'token_id', 'trace'] as const) {
    if (f[k].trim()) p.set(k, f[k].trim());
  }
  p.set('limit', '500');
  return p.toString();
}

function exportCsv(entries: AuditEntry[]) {
  const cols = ['ts', 'status', 'role', 'user_name', 'username', 'auth_method', 'credential_id', 'client_ip', 'tool', 'row_count', 'mask_level', 'block_reason', 'duration_ms', 'trace_id'];
  const lines = [cols.join(',')];
  for (const e of entries) {
    const a = e.actor || {}, au = e.auth || {}, n = e.network || {}, r = e.result || {};
    const row = [e.ts, r.status, a.role, a.user_name, a.username, au.method, au.credential_id, n.client_ip, e.request?.tool, r.row_count, r.mask_level, r.block_reason, e.duration_ms, e.trace_id];
    lines.push(row.map((v) => {
      const s = String(v ?? '');
      return /[",\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
    }).join(','));
  }
  const blob = new Blob(['\ufeff' + lines.join('\n')], { type: 'text/csv;charset=utf-8' });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = 'inloe-audit-' + new Date().toISOString().slice(0, 10) + '.csv';
  a.click();
  URL.revokeObjectURL(a.href);
}

export function Audit() {
  const toast = useToast();
  const [params] = useSearchParams();
  const [filters, setFilters] = useState<Filters>(() => ({
    ...DEFAULT,
    tool: params.get('tool') || '',
    token_id: params.get('token_id') || '',
    trace: params.get('trace') || '',
  }));
  const [data, setData] = useState<AuditResponse | null>(null);
  const [auto, setAuto] = useState(false);
  const [detail, setDetail] = useState<AuditEntry | null>(null);
  const filtersRef = useRef(filters);
  filtersRef.current = filters;

  const load = useCallback(async (f: Filters) => {
    try {
      const res = await api<AuditResponse>('/admin/api/audit?' + qs(f));
      setData(res);
    } catch (err) {
      toast('审计查询失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  }, [toast]);

  useEffect(() => { void load(filtersRef.current); }, [load]);
  useEffect(() => {
    if (!auto) return;
    const timer = window.setInterval(() => void load(filtersRef.current), 15000);
    return () => window.clearInterval(timer);
  }, [auto, load]);

  const set = (k: keyof Filters, v: string) => setFilters((p) => ({ ...p, [k]: v }));
  const entries = data?.entries || [];

  const filterBy = (k: 'trace' | 'token_id', v: string) => {
    const next = { ...filtersRef.current, [k]: v };
    setFilters(next);
    setDetail(null);
    void load(next);
  };

  return (
    <>
      <PageHead title="审计日志" desc="全链路调用审计 · BLOCKED 含未认证 401、参数越界、越权拦截" />

      <Card className="section-gap">
        <div className="toolbar" style={{ marginBottom: 0 }}>
          <select className="select" value={filters.days} onChange={(e) => set('days', e.target.value)}>
            <option value="1">今天</option><option value="3">近 3 天</option><option value="7">近 7 天</option>
            <option value="30">近 30 天</option><option value="180">近 180 天</option>
          </select>
          <select className="select" value={filters.status} onChange={(e) => set('status', e.target.value)}>
            <option value="">全部状态</option><option value="OK">OK</option><option value="BLOCKED">BLOCKED</option><option value="ERROR">ERROR</option>
          </select>
          <select className="select" value={filters.tool} onChange={(e) => set('tool', e.target.value)}>
            <option value="">全部工具</option>
            <optgroup label="招采">
              {PROCUREMENT_TOOLS.map((t) => <option key={t}>{t}</option>)}
              <option value="(未认证)">(未认证)</option>
            </optgroup>
          </select>
          <select className="select" value={filters.role} onChange={(e) => set('role', e.target.value)}>
            <option value="">全部角色</option>{ROLES.map((r) => <option key={r}>{r}</option>)}
          </select>
          <input className="input" style={{ width: 130 }} placeholder="令牌 zt-…" value={filters.token_id} onChange={(e) => set('token_id', e.target.value)} />
          <input className="input" style={{ width: 130 }} placeholder="trace 前缀" value={filters.trace} onChange={(e) => set('trace', e.target.value)} />
          <Button variant="primary" icon={<IconSearch size={15} />} onClick={() => void load(filters)}>查询</Button>
          <span className="sep" />
          <label className="check"><input type="checkbox" checked={auto} onChange={(e) => setAuto(e.target.checked)} />自动刷新(15s)</label>
          <Button icon={<IconDownload size={15} />} disabled={!entries.length} onClick={() => { exportCsv(entries); toast(`已导出 ${entries.length} 条`); }}>导出 CSV</Button>
        </div>
      </Card>

      {data && (
        <div className="toolbar">
          <span className="chip">共 <b>{data.summary.total}</b> 条</span>
          <span className="chip ok">OK <b>{data.summary.ok}</b></span>
          <span className="chip bad">BLOCKED <b>{data.summary.blocked}</b></span>
          <span className="chip warn">ERROR <b>{data.summary.error}</b></span>
          {data.truncated && <span className="chip">仅显示最近 500 条</span>}
        </div>
      )}

      <div className="table-wrap">
        <table>
          <thead><tr>
            <th>时间</th><th>状态</th><th>角色</th><th>使用人</th><th>认证</th><th>来源 IP</th>
            <th>工具</th><th>结果</th><th>耗时</th><th>trace</th>
          </tr></thead>
          <tbody>
            {entries.length === 0 ? (
              <tr><td colSpan={10}><Empty text="没有符合条件的记录" /></td></tr>
            ) : entries.map((e, i) => {
              const a = e.actor || {}, n = e.network || {}, r = e.result || {}, au = e.auth || {};
              return (
                <tr key={i} className="clickable" onClick={() => setDetail(e)}>
                  <td className="mono">{e.ts}</td>
                  <td><Status value={r.status || '?'} /></td>
                  <td>{a.role || '-'}</td>
                  <td>{a.user_name || '-'}{a.username && <span className="sub">{a.username}</span>}</td>
                  <td className="mono">{au.credential_id || (au.method === 'none' ? <span className="muted">未认证</span> : au.method || '-')}</td>
                  <td className="mono">{n.client_ip || '-'}</td>
                  <td className="mono">{e.request?.tool || '-'}</td>
                  <td>{r.status === 'OK' ? `rows=${r.row_count ?? 0} · ${r.mask_level || ''}` : <span className="reason" title={r.block_reason}>{r.block_reason || '-'}</span>}</td>
                  <td className="muted">{e.duration_ms ?? ''}ms</td>
                  <td className="mono">{String(e.trace_id || '').slice(0, 8)}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      <p className="note">点击任意行查看完整链路（含 SQL 与参数，敏感）。</p>

      <Modal open={detail !== null} title={`审计明细 · ${String(detail?.trace_id || '').slice(0, 8)}`} onClose={() => setDetail(null)}>
        {detail && (
          <>
            <pre>{JSON.stringify(detail, null, 2)}</pre>
            <div style={{ display: 'flex', gap: 8, marginTop: 14, flexWrap: 'wrap' }}>
              <Button icon={<IconCopy size={15} />} onClick={async () => {
                try { await navigator.clipboard.writeText(JSON.stringify(detail, null, 2)); toast('已复制'); }
                catch { toast('复制失败，请手动选择', 'bad'); }
              }}>复制 JSON</Button>
              <Button icon={<IconAudit size={15} />} onClick={() => filterBy('trace', String(detail.trace_id || '').slice(0, 8))}>按此 trace 过滤</Button>
              {detail.auth?.credential_id && (
                <Button onClick={() => filterBy('token_id', detail.auth!.credential_id!)}>按此令牌过滤（{detail.auth.credential_id}）</Button>
              )}
            </div>
          </>
        )}
      </Modal>
    </>
  );
}