import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from 'react';
import { api, setUnauthorizedHandler } from '../api/client';
import type { SessionInfo } from '../api/types';

interface AuthState {
  ready: boolean;
  authed: boolean;
  passwordSet: boolean;
  login: (password: string) => Promise<void>;
  logout: () => Promise<void>;
}

const AuthCtx = createContext<AuthState>({
  ready: false, authed: false, passwordSet: true,
  login: async () => {}, logout: async () => {},
});
export const useAuth = () => useContext(AuthCtx);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [ready, setReady] = useState(false);
  const [authed, setAuthed] = useState(false);
  const [passwordSet, setPasswordSet] = useState(true);

  const refresh = useCallback(async () => {
    try {
      const s = await api<SessionInfo>('/admin/api/session');
      setAuthed(s.authed);
      setPasswordSet(s.password_set);
    } catch {
      setAuthed(false);
    } finally {
      setReady(true);
    }
  }, []);

  useEffect(() => {
    setUnauthorizedHandler(() => setAuthed(false));
    void refresh();
    return () => setUnauthorizedHandler(null);
  }, [refresh]);

  const login = useCallback(async (password: string) => {
    await api('/admin/api/login', { body: { password } });
    setAuthed(true);
  }, []);

  const logout = useCallback(async () => {
    try { await api('/admin/api/logout', { body: {} }); } catch { /* 忽略 */ }
    setAuthed(false);
  }, []);

  return (
    <AuthCtx.Provider value={{ ready, authed, passwordSet, login, logout }}>
      {children}
    </AuthCtx.Provider>
  );
}