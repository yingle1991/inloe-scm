import { useState, type FormEvent } from 'react';
import { useAuth } from '../hooks/useAuth';
import { IconLogo, IconLock } from './icons';
import { Button, useToast } from './ui';

export function Login() {
  const { login, passwordSet } = useAuth();
  const toast = useToast();
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!password) { toast('请输入管理员密码', 'bad'); return; }
    setBusy(true);
    try {
      await login(password);
      setPassword('');
    } catch (err) {
      toast('登录失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="login-wrap">
      <div className="login-card">
        <div className="login-brand">
          <span className="brand-logo"><IconLogo size={34} /></span>
          <h1><b>Inloe</b> 管理平台</h1>
          <p>统一权限 · 能力分发 · 记忆与知识</p>
        </div>
        <div className="card">
          {!passwordSet ? (
            <div className="hint-block">
              服务器尚未设置管理员密码。请在网关服务器执行：<br />
              <span className="mono">python -m zc_gateway.cli adminpass set</span>
            </div>
          ) : (
            <form onSubmit={submit}>
              <div className="field" style={{ marginBottom: 16 }}>
                <label>管理员密码</label>
                <input
                  className="input"
                  type="password"
                  value={password}
                  autoFocus
                  autoComplete="current-password"
                  placeholder="请输入管理员密码"
                  onChange={(e) => setPassword(e.target.value)}
                />
              </div>
              <Button variant="primary" block type="submit" disabled={busy} icon={<IconLock size={15} />}>
                {busy ? '正在登录…' : '登录'}
              </Button>
              <p className="note">会话 12 小时；连续失败 5 次将限流 5 分钟。</p>
            </form>
          )}
        </div>
      </div>
    </div>
  );
}