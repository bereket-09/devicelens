import React, { createContext, useContext, useState, useEffect } from 'react';
import { User } from '../types/contracts';
import { api } from '../api/client';

interface AuthContextType {
  user: User | null;
  loading: boolean;
  login: (username: string, password?: string) => Promise<void>;
  logout: () => void;
  hasRole: (role: "admin" | "fraud" | "marketing" | "viewer") => boolean;
  switchRole: (role: "admin" | "fraud" | "marketing" | "viewer") => void;
}

const AuthContext = createContext<AuthContextType | undefined>(undefined);

export const AuthProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  // Start from the last known user so the console paints at once; /auth/me re-checks in the background
  // and signs out if the token is no longer valid.
  const cached = (() => {
    try { return JSON.parse(localStorage.getItem('devicelens_user') || 'null') as User | null; } catch { return null; }
  })();
  const [user, setUserState] = useState<User | null>(cached);
  const [loading, setLoading] = useState<boolean>(!cached);
  const setUser = (u: User | null) => {
    setUserState(u);
    try { u ? localStorage.setItem('devicelens_user', JSON.stringify(u)) : localStorage.removeItem('devicelens_user'); } catch { /* storage off */ }
  };

  useEffect(() => {
    api.getMe()
      .then(u => setUser(u && (u as User).roles ? u : null))
      // only an auth failure signs out; a network blip keeps the session
      .catch(e => { if (/HTTP (401|403)/.test(String((e as Error).message)) || !cached) setUser(null); })
      .finally(() => setLoading(false));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const login = async (username: string, password?: string) => {
    const res = await api.login(username, password);
    setUser(res.user);
  };

  const logout = () => {
    api.clearToken();
    setUser(null);
  };

  const hasRole = (role: "admin" | "fraud" | "marketing" | "viewer") => {
    if (!user) return false;
    if (user.roles.includes("admin")) return true; // admin can do everything
    return user.roles.includes(role);
  };

  const switchRole = (role: "admin" | "fraud" | "marketing" | "viewer") => {
    if (!user) return;
    const updated: User = {
      ...user,
      roles: [role]
    };
    setUser(updated);
  };

  return (
    <AuthContext.Provider value={{ user, loading, login, logout, hasRole, switchRole }}>
      {children}
    </AuthContext.Provider>
  );
};

export const useAuth = () => {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error("useAuth must be used within an AuthProvider");
  return ctx;
};
