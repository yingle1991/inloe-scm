import { useCallback, useEffect, useState } from 'react';
import { api } from '../api/client';
import type { PolicyResponse } from '../api/types';
import { IconDatabase, IconRefresh, IconShield } from '../components/icons';
import { Button, Card, Empty, PageHead, Status, useConfirm, useToast } from '../components/ui';

export function Policy() {
  const toast = useToast();
  const confirm = useConfirm();
  const [policy, setPolicy] = useState<PolicyResponse | null>(null);
  const [inloeRoles, setInloeRoles] = useState<Record<string, string>>({});
  const [saving, setSaving] = useState(false);

  const load = useCallback(async () => {
    try {
      const data = await api<PolicyResponse>('/admin/api/policy');
      setPolicy(data);
      const map: Record<string, string> = {};
      const roles = data.apps?.inloe?.roles || {};
      for (const [role, perms] of Object.entries(roles)) map[role] = (perms || [])[0] || '';
      setInloeRoles(map);
    } catch (err) {
      toast('策略加载失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  }, [toast]);

  useEffect(() => { void load(); }, [load]);

  const permValues = policy?.permission_values || [];
  const roleNames = policy ? Object.keys(policy.apps?.inloe?.roles || {}) : [];

  const saveRoles = async () => {
    const ok = await confirm({
      title: '保存权限映射',
      message: '确认保存 Inloe 角色→权限映射？将热生效（无需重启网关），已登录用户的会话权限会在下次校验时按新映射更新。',
      confirmText: '保存并热生效',
    });
    if (!ok) return;
    setSaving(true);
    try {
      const roles: Record<string, string[]> = {};
      for (const [role, value] of Object.entries(inloeRoles)) roles[role] = value ? [value] : [];
      await api('/admin/api/policy/inloe-roles', { body: { roles } });
      toast('权限映射已保存并热生效');
      void load();
    } catch (err) {
      toast('保存失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    } finally {
      setSaving(false);
    }
  };

  return (
    <>
      <PageHead title="角色与配额" desc="应用权限映射 · 数仓角色脱敏与配额 · 策略热生效" />

      <Card
        title="Inloe 应用权限映射"
        icon={<IconShield size={16} />}
        desc="每个应用角色映射到一个平台权限；选择「拒绝登录」将禁止该角色登录 Inloe。保存后热生效。"
        className="section-gap"
      >
        <div className="table-wrap" style={{ marginBottom: 14 }}>
          <table>
            <thead><tr><th>应用角色</th><th>说明</th><th>映射权限</th></tr></thead>
            <tbody>
              {roleNames.length === 0 ? (
                <tr><td colSpan={3}><Empty text="暂无角色映射" /></td></tr>
              ) : roleNames.map((role) => (
                <tr key={role}>
                  <td className="mono">{role}</td>
                  <td className="sub">{policy?.roles?.[role]?.desc || '-'}</td>
                  <td>
                    <select className="select" style={{ width: 200 }} value={inloeRoles[role] ?? ''}
                      onChange={(e) => setInloeRoles((p) => ({ ...p, [role]: e.target.value }))}>
                      <option value="">拒绝登录</option>
                      {permValues.map((v) => <option key={v} value={v}>{v}</option>)}
                    </select>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <Button variant="primary" disabled={saving || roleNames.length === 0} onClick={() => void saveRoles()}>
          {saving ? '保存中…' : '保存映射（热生效）'}
        </Button>
      </Card>

      <Card title="数仓角色策略" icon={<IconDatabase size={16} />} desc="招采数仓各角色的脱敏级别、可用工具与查询配额（只读展示，修改请编辑网关 policy 配置）。">
        <div className="table-wrap">
          <table>
            <thead><tr>
              <th>角色</th><th>说明</th><th>脱敏级别</th><th>可用工具</th>
              <th>单次行数上限</th><th>每日行配额</th><th>每日查询配额</th>
            </tr></thead>
            <tbody>
              {!policy || Object.keys(policy.roles).length === 0 ? (
                <tr><td colSpan={7}><Empty text="暂无角色策略" /></td></tr>
              ) : Object.entries(policy.roles).map(([role, p]) => {
                const tools = p.tools || [];
                const toolsText = tools.includes('*') ? '全部' : tools.join(', ') || '-';
                return (
                  <tr key={role}>
                    <td className="mono">{role}</td>
                    <td className="sub">{p.desc || '-'}</td>
                    <td><Status value={p.mask_level || '-'} kind="info" /></td>
                    <td className="sub" style={{ maxWidth: 260 }}>{toolsText}</td>
                    <td className="mono">{p.max_rows_per_query ?? '-'}</td>
                    <td className="mono">{p.daily_row_quota ?? '-'}</td>
                    <td className="mono">{p.daily_query_quota ?? '-'}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </Card>

      {policy && (
        <Card title="策略元信息" className="section-gap">
          <dl className="kv">
            <dt>策略版本</dt><dd className="mono">{policy.version ?? '-'}</dd>
            <dt>允许数据库</dt><dd className="mono">{(policy.allowed_databases || []).join(', ') || '-'}</dd>
            <dt>审计日志目录</dt><dd className="mono">{policy.audit?.log_dir || '-'}</dd>
            <dt>审计保留天数</dt><dd className="mono">{policy.audit?.retention_days ?? '-'}</dd>
          </dl>
          <div className="toolbar" style={{ marginTop: 16 }}>
            <Button icon={<IconRefresh size={15} />} onClick={() => void load()}>重新加载策略</Button>
          </div>
        </Card>
      )}
    </>
  );
}