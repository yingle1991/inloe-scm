import { useEffect, useState } from 'react';
import { NavLink, Outlet, useLocation } from 'react-router-dom';
import { api } from '../api/client';
import type { Overview } from '../api/types';
import { useAuth } from '../hooks/useAuth';
import { ALL_ITEMS, NAV } from '../nav';
import { IconClock, IconLogo, IconLogout, IconServer } from './icons';

export function Shell() {
  const { logout } = useAuth();
  const location = useLocation();
  const [ov, setOv] = useState<Overview | null>(null);
  const current = ALL_ITEMS.find((i) => i.path === location.pathname);

  useEffect(() => {
    let alive = true;
    const load = () => api<Overview>('/admin/api/overview').then((o) => { if (alive) setOv(o); }).catch(() => {});
    void load();
    const timer = window.setInterval(load, 30000);
    return () => { alive = false; window.clearInterval(timer); };
  }, []);

  return (
    <div className="shell">
      <aside className="sidebar">
        <div className="brand">
          <span className="brand-logo"><IconLogo size={22} /></span>
          <span>
            <span className="brand-name"><b>Inloe</b> 管理平台</span>
            <span className="brand-sub" style={{ display: 'block' }}>权限 · 能力 · 记忆 · 知识</span>
          </span>
        </div>
        <nav className="nav">
          {NAV.map((group) => (
            <div className="nav-group" key={group.title}>
              <div className="nav-group-title">{group.title}</div>
              {group.items.map((item) => (
                <NavLink
                  key={item.path}
                  to={item.path}
                  end={item.path === '/'}
                  className={({ isActive }) => `nav-item ${isActive ? 'active' : ''}`}
                >
                  <item.icon size={18} />
                  <span>{item.label}</span>
                  {item.tag && <span className="nav-tag">{item.tag}</span>}
                </NavLink>
              ))}
            </div>
          ))}
        </nav>
        <div className="sidebar-foot">
          统一权限管控 · 能力分发<br />记忆与知识 · 全链路审计
        </div>
      </aside>

      <div className="main">
        <header className="topbar">
          <span className="topbar-title">{current?.label || 'Inloe 管理平台'}</span>
          <div className="topbar-chips">
            {ov && (
              <>
                <span className="chip accent"><IconServer size={13} /><b>{ov.service.name}</b> v{ov.service.version}</span>
                <span className="chip ok">今日 OK <b>{ov.today.queries}</b> · 行数 <b>{ov.today.rows}</b></span>
                <span className="chip">令牌 <b>{ov.tokens.enabled}/{ov.tokens.total}</b></span>
                <span className="chip mono"><IconClock size={13} />{ov.server_time}</span>
              </>
            )}
            <button className="btn ghost sm" onClick={() => void logout()}><IconLogout size={15} />退出</button>
          </div>
        </header>
        <main className="content">
          <Outlet />
        </main>
      </div>
    </div>
  );
}