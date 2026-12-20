import { useCallback, useEffect, useState } from 'react';
import { api } from '../api/client';
import type { UserRow, UsersResponse } from '../api/types';
import { IconLock, IconPlus, IconRefresh, IconTrash, IconUsers } from '../components/icons';
import { Button, Card, Empty, Field, Modal, PageHead, Status, useConfirm, useToast } from '../components/ui';

export function Users() {
  const toast = useToast();
  const confirm = useConfirm();
  const [rows, setRows] = useState<UserRow[]>([]);
  const [roleOptions, setRoleOptions] = useState<string[]>([]);
  const [passwdUser, setPasswdUser] = useState<string | null>(null);
  const [newPw, setNewPw] = useState('');
  const [form, setForm] = useState({ username: '', password: '', role: 'guest', name: '', dept: '', user_id: '' });

  const load = useCallback(async () => {
    try {
      const data = await api<UsersResponse>('/admin/api/users');
      setRows(data.users);
      const opts = Object.keys(data.role_permissions || {});
      setRoleOptions(opts);
      setForm((f) => ({ ...f, role: opts.includes(f.role) ? f.role : opts.includes('guest') ? 'guest' : opts[0] || '' }));
    } catch (err) {
      toast('账号加载失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  }, [toast]);

  useEffect(() => { void load(); }, [load]);
  const set = (k: keyof typeof form, v: string) => setForm((p) => ({ ...p, [k]: v }));

  const add = async () => {
    if (!form.username.trim()) { toast('请填写用户名', 'bad'); return; }
    if (form.password.length < 8) { toast('密码至少 8 位', 'bad'); return; }
    const ok = await confirm({ title: '新增账号', message: `确认新增账号 ${form.username.trim()}（角色 ${form.role}）？`, confirmText: '新增' });
    if (!ok) return;
    try {
      await api('/admin/api/users/add', { body: { ...form, username: form.username.trim(), name: form.name.trim(), dept: form.dept.trim(), user_id: form.user_id.trim() } });
      toast('已新增 ' + form.username.trim());
      setForm((f) => ({ ...f, username: '', password: '', name: '', dept: '', user_id: '' }));
      void load();
    } catch (err) {
      toast('新增失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  };

  const changeRole = async (u: UserRow, role: string) => {
    if (role === u.role) return;
    const ok = await confirm({ title: '修改角色', message: `确认把 ${u.username} 的角色从 ${u.role} 改为 ${role}？Inloe 权限将按新角色映射，30 秒内同步其登录会话。`, confirmText: '修改' });
    if (!ok) { void load(); return; }
    try {
      await api('/admin/api/users/role', { body: { username: u.username, role } });
      toast(`已改角色：${u.username} → ${role}`);
      void load();
    } catch (err) {
      toast('改角色失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
      void load();
    }
  };

  const toggle = async (u: UserRow) => {
    const enabled = u.enabled !== false;
    if (enabled) {
      const ok = await confirm({ title: '禁用账号', danger: true, message: `确认禁用 ${u.username}？禁用后立即踢出其所有登录会话。`, confirmText: '禁用' });
      if (!ok) return;
    }
    try {
      await api('/admin/api/users/' + (enabled ? 'disable' : 'enable'), { body: { username: u.username } });
      toast((enabled ? '已禁用 ' : '已启用 ') + u.username);
      void load();
    } catch (err) {
      toast('操作失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  };

  const remove = async (u: UserRow) => {
    const ok = await confirm({ title: '删除账号', danger: true, message: `确认删除账号 ${u.username}？此操作不可恢复。`, confirmText: '删除' });
    if (!ok) return;
    try {
      await api('/admin/api/users/delete', { body: { username: u.username } });
      toast('已删除 ' + u.username);
      void load();
    } catch (err) {
      toast('操作失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  };

  const resetPw = async () => {
    if (!newPw) { toast('请输入新密码', 'bad'); return; }
    try {
      await api('/admin/api/users/passwd', { body: { username: passwdUser, password: newPw } });
      toast('密码已重置');
      setPasswdUser(null);
      setNewPw('');
      void load();
    } catch (err) {
      toast('操作失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  };

  return (
    <>
      <PageHead title="应用账号" desc="Inloe 登录账号 · 库内仅存 pbkdf2 哈希 · 角色决定应用权限" />

      <Card title="新增应用账号" icon={<IconUsers size={16} />} desc="角色映射见「角色与配额」页，可在线修改并热生效；禁用账号会立即踢出其所有登录会话。" className="section-gap">
        <div className="form-grid">
          <Field label="用户名（登录名）"><input className="input" value={form.username} placeholder="zhangsan" onChange={(e) => set('username', e.target.value)} /></Field>
          <Field label="初始密码（至少 8 位）"><input className="input" type="password" value={form.password} placeholder="••••••••" autoComplete="new-password" onChange={(e) => set('password', e.target.value)} /></Field>
          <Field label="角色">
            <select className="select" value={form.role} onChange={(e) => set('role', e.target.value)}>
              {roleOptions.map((r) => <option key={r}>{r}</option>)}
            </select>
          </Field>
          <Field label="姓名"><input className="input" value={form.name} placeholder="张三" onChange={(e) => set('name', e.target.value)} /></Field>
          <Field label="部门（可选）"><input className="input" value={form.dept} onChange={(e) => set('dept', e.target.value)} /></Field>
          <Field label="工号/ID（可选）"><input className="input" value={form.user_id} onChange={(e) => set('user_id', e.target.value)} /></Field>
        </div>
        <Button variant="primary" icon={<IconPlus size={15} />} onClick={() => void add()}>新增账号</Button>
      </Card>

      <div className="toolbar">
        <span className="muted">共 {rows.length} 个应用账号</span>
        <span className="sep" />
        <Button icon={<IconRefresh size={15} />} onClick={() => void load()}>刷新</Button>
      </div>

      <div className="table-wrap">
        <table>
          <thead><tr>
            <th>用户名</th><th>姓名</th><th>角色</th><th>Inloe 权限</th><th>部门</th>
            <th>状态</th><th>最近更新</th><th>操作</th>
          </tr></thead>
          <tbody>
            {rows.length === 0 ? (
              <tr><td colSpan={8}><Empty text="暂无应用账号，用上方表单新增" /></td></tr>
            ) : rows.map((u) => {
              const enabled = u.enabled !== false;
              const perms = (u.permissions || []).join(', ');
              return (
                <tr key={u.username}>
                  <td className="mono">{u.username}</td>
                  <td>{u.name || '-'}</td>
                  <td>
                    <select className="select" style={{ width: 140 }} value={u.role} onChange={(e) => void changeRole(u, e.target.value)}>
                      {roleOptions.map((r) => <option key={r}>{r}</option>)}
                    </select>
                  </td>
                  <td>{perms || <Status value="拒绝登录" kind="bad" />}</td>
                  <td>{u.dept || '-'}</td>
                  <td><Status value={enabled ? '启用' : '已禁用'} kind={enabled ? 'ok' : 'bad'} /></td>
                  <td className="mono">{u.updated_at || '-'}</td>
                  <td>
                    <div className="actions">
                      <Button size="sm" icon={<IconLock size={13} />} onClick={() => { setPasswdUser(u.username); setNewPw(''); }}>重置密码</Button>
                      <Button size="sm" variant={enabled ? 'danger' : 'default'} onClick={() => void toggle(u)}>{enabled ? '禁用' : '启用'}</Button>
                      <Button size="sm" variant="danger" icon={<IconTrash size={13} />} onClick={() => void remove(u)}>删除</Button>
                    </div>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      <Modal open={passwdUser !== null} title={`重置密码 · ${passwdUser || ''}`} onClose={() => setPasswdUser(null)} width={460}>
        <p className="note" style={{ marginTop: 0 }}>新密码至少 8 位。重置后该用户已登录的会话仍有效；如需强制下线请先禁用再启用。</p>
        <input className="input" type="password" placeholder="新密码（至少 8 位）" autoComplete="new-password" value={newPw} onChange={(e) => setNewPw(e.target.value)} />
        <Button variant="primary" style={{ marginTop: 14 }} onClick={() => void resetPw()}>确认重置</Button>
      </Modal>
    </>
  );
}