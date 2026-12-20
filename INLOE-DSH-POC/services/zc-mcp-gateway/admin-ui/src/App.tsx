import { HashRouter, Navigate, Route, Routes } from 'react-router-dom';
import { Login } from './components/Login';
import { Shell } from './components/Shell';
import { ConfirmProvider, ToastProvider } from './components/ui';
import { AuthProvider, useAuth } from './hooks/useAuth';
import { Audit } from './pages/Audit';
import { Knowledge } from './pages/Knowledge';
import { Managed } from './pages/Managed';
import { Memories } from './pages/Memories';
import { Overview } from './pages/Overview';
import { Packages } from './pages/Packages';
import { Policy } from './pages/Policy';
import { Tokens } from './pages/Tokens';
import { Users } from './pages/Users';
import { IconLogo } from './components/icons';

function Gate() {
  const { ready, authed } = useAuth();
  if (!ready) {
    return (
      <div className="login-wrap">
        <div className="login-brand">
          <span className="brand-logo"><IconLogo size={34} /></span>
          <p>正在连接网关…</p>
        </div>
      </div>
    );
  }
  if (!authed) return <Login />;
  return (
    <Routes>
      <Route element={<Shell />}>
        <Route path="/" element={<Overview />} />
        <Route path="/audit" element={<Audit />} />
        <Route path="/users" element={<Users />} />
        <Route path="/tokens" element={<Tokens />} />
        <Route path="/policy" element={<Policy />} />
        <Route path="/packages" element={<Packages />} />
        <Route path="/managed" element={<Managed />} />
        <Route path="/memories" element={<Memories />} />
        <Route path="/knowledge" element={<Knowledge />} />
        <Route path="*" element={<Navigate to="/" replace />} />
      </Route>
    </Routes>
  );
}

export default function App() {
  return (
    <HashRouter>
      <AuthProvider>
        <ToastProvider>
          <ConfirmProvider>
            <Gate />
          </ConfirmProvider>
        </ToastProvider>
      </AuthProvider>
    </HashRouter>
  );
}