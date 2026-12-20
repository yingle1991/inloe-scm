import { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../api/client';
import type { AuditResponse, Overview as OverviewData, PackageRow, TokenRow, UserRow, MemoryRow } from '../api/types';
import {
  IconAudit, IconKnowledge, IconMemory, IconPackage, IconRefresh,
  IconShield, IconToken, IconUsers,
} from '../components/icons';
import { Button, Card, Empty, PageHead, Stat, Status, useToast } from '../components/ui';

interface Dash {
  ov: OverviewData;
  audit: AuditResponse;
  tokens: TokenRow[];
  users: UserRow[];
  packages: PackageRow[];
  memories: MemoryRow[];
}

export function Overview() {
  const toast = useToast();
  const [data, setData] = useState<Dash | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    setBusy(true);
    try {
      const [ov, audit, tokens, users, packages, memories] = await Promise.all([
        api<OverviewData>('/admin/api/overview'),
        api<AuditResponse>('/admin/api/audit?days=1&limit=8'),
        api<{ tokens: TokenRow[] }>('/admin/api/tokens'),
        api<{ users: UserRow[] }>('/admin/api/users'),
        api<{ packages: PackageRow[] }>('/admin/api/packages'),
        api<{ memories: MemoryRow[] }>('/admin/api/memories'),
      ]);
      setData({ ov, audit, tokens: tokens.tokens, users: users.users, packages: packages.packages, memories: memories.memories });
    } catch (err) {
      toast('概览加载失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    } finally {
      setBusy(false);
    }
  }, [toast]);

  useEffect(() => { void load(); }, [load]);

  const managedCount = data?.packages.filter((p) => p.managed).length ?? 0;
  const enabledTokens = data?.tokens.filter((t) => t.enabled !== false).length ?? 0;

  return (
    <>
      <PageHead title="平台概览" desc="Inloe 管理平台运行态势 · 权限、能力、记忆与知识统一管控">
        <Button icon={<IconRefresh size={15} />} onClick={() => void load()} disabled={busy}>刷新</Button>
      </PageHead>

      <div className="stat-grid">
        <Stat tone="accent" label="今日 OK 查询" icon={<IconAudit size={14} />} value={data?.ov.today.queries ?? '—'} sub={`返回行数 ${data?.ov.today.rows ?? '—'}`} />
        <Stat tone="ok" label="启用令牌" icon={<IconToken size={14} />} value={enabledTokens} unit={`/ ${data?.tokens.length ?? 0}`} sub="令牌即身份，调用全入审计" />
        <Stat label="应用账号" icon={<IconUsers size={14} />} value={data?.users.length ?? '—'} sub="Inloe 登录账号" />
        <Stat tone="warn" label="受管扩展" icon={<IconPackage size={14} />} value={managedCount} unit={`/ ${data?.packages.length ?? 0}`} sub="登录即自动安装并锁定" />
        <Stat label="记忆用户" icon={<IconMemory size={14} />} value={data?.memories.length ?? '—'} sub="按账号存储于网关" />
      </div>

      <Card
        title="最近调用" icon={<IconAudit size={16} />}
        desc="今日最新 8 条调用链路，点击「审计日志」查看完整明细与拦截原因。"
        className="section-gap"
      >
        {data && data.audit.entries.length > 0 ? (
          <div className="table-wrap">
            <table>
              <thead><tr><th>时间</th><th>状态</th><th>角色</th><th>使用人</th><th>工具</th><th>结果</th><th>耗时</th></tr></thead>
              <tbody>
                {data.audit.entries.map((e, i) => {
                  const r = e.result || {};
                  return (
                    <tr key={i}>
                      <td className="mono">{e.ts}</td>
                      <td><Status value={r.status || '?'} /></td>
                      <td>{e.actor?.role || '-'}</td>
                      <td>{e.actor?.user_name || '-'}{e.actor?.username && <span className="sub">{e.actor.username}</span>}</td>
                      <td className="mono">{e.request?.tool || '-'}</td>
                      <td>{r.status === 'OK' ? `rows=${r.row_count ?? 0}` : <span className="reason" title={r.block_reason}>{r.block_reason || '-'}</span>}</td>
                      <td className="muted">{e.duration_ms ?? ''}ms</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        ) : (
          <Empty text="今日暂无调用记录" />
        )}
        <div style={{ marginTop: 14 }}>
          <Link to="/audit" className="btn sm">进入审计日志</Link>
        </div>
      </Card>

      <Card title="平台能力" icon={<IconShield size={16} />} desc="面向各应用场景的统一管控底座。">
        <div className="feature-grid" style={{ maxWidth: 'none' }}>
          <Link to="/policy" className="feature hover" style={{ display: 'block' }}>
            <h4><IconShield size={15} />权限管控</h4>
            <p>登录角色 → 应用权限映射，脱敏级别与日配额，热生效。</p>
          </Link>
          <Link to="/packages" className="feature hover" style={{ display: 'block' }}>
            <h4><IconPackage size={15} />能力分发</h4>
            <p>插件与技能服务端托管，客户端在线安装，受管自动锁定。</p>
          </Link>
          <Link to="/memories" className="feature hover" style={{ display: 'block' }}>
            <h4><IconMemory size={15} />上下文记忆</h4>
            <p>按账号沉淀用户记忆，自动汇总与手动维护，可查看清空。</p>
          </Link>
          <Link to="/knowledge" className="feature hover" style={{ display: 'block' }}>
            <h4><IconKnowledge size={15} />知识库</h4>
            <p>规划中：统一知识源接入与检索，支撑各场景问答。</p>
          </Link>
        </div>
      </Card>
    </>
  );
}