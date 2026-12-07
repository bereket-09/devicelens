import React, { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useAuth } from '../../context/AuthContext';
import { useToast } from '../../context/ToastContext';
import { api } from '../../api/client';

export const LoginPage: React.FC = () => {
  const { login } = useAuth();
  const navigate = useNavigate();
  const { addToast } = useToast();

  const [username, setUsername] = useState(api.isMock ? 'admin' : '');
  const [password, setPassword] = useState(api.isMock ? '••••••••' : '');
  const [loading, setLoading] = useState(false);

  const handleLogin = async (targetUsername?: string) => {
    const userToLogin = targetUsername || username;
    try {
      setLoading(true);
      await login(userToLogin, password);
      addToast({
        type: 'success',
        title: 'Authentication Successful',
        message: `Welcome, ${userToLogin}. Access granted to DMC Control Center.`
      });
      navigate('/operate/overview');
    } catch {
      addToast({
        type: 'error',
        title: 'Authentication Failed',
        message: 'Wrong username or password.'
      });
    } finally {
      setLoading(false);
    }
  };

  const handleRoleQuickSelect = (roleUser: string) => {
    setUsername(roleUser);
    handleLogin(roleUser);
  };

  return (
    <div
      style={{
        minHeight: '100vh',
        display: 'grid',
        placeItems: 'center',
        background: 'var(--bg)',
        padding: 20
      }}
    >
      <div
        className="panel"
        style={{
          width: '100%',
          maxWidth: 420,
          padding: '32px 36px',
          boxShadow: '0 24px 60px rgba(0,0,0,0.5)',
          animation: 'rise 0.4s var(--ease)'
        }}
      >
        {/* Brand Header */}
        <div style={{ textAlign: 'center', marginBottom: 26 }}>
          <div style={{ display: 'inline-flex', alignItems: 'center', justifyContent: 'center', marginBottom: 12 }}>
            <svg width="38" height="38" viewBox="0 0 40 40">
              <rect x="1" y="1" width="38" height="38" rx="10" fill="var(--acc)" />
              <circle cx="19" cy="19" r="9.5" fill="none" stroke="var(--accink)" strokeWidth="2.6" />
              <circle cx="19" cy="19" r="3.4" fill="var(--accink)" />
              <path d="M26 26l6 6" stroke="var(--accink)" strokeWidth="2.8" strokeLinecap="round" />
            </svg>
          </div>
          <h1 style={{ fontSize: 22, margin: 0, fontWeight: 700, color: 'var(--fg)' }}>
            DeviceLens DMC
          </h1>
          <span style={{ fontSize: 13, color: 'var(--mut)', marginTop: 4, display: 'block' }}>
            Telecom Device Management Center Operator Console
          </span>
          {api.isMock && (
            <div style={{ marginTop: 8 }}>
              <span className="env mock">DEMO / MOCK MODE ACTIVE</span>
            </div>
          )}
        </div>

        {/* Quick Mock Persona Switcher (mock mode only) */}
        {api.isMock && (<>
        <div style={{ marginBottom: 20 }}>
          <div className="eyebrow" style={{ fontSize: 10, marginBottom: 8, textAlign: 'center' }}>
            Quick Sign-In As Persona
          </div>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 6 }}>
            <button
              type="button"
              className="btn sm"
              onClick={() => handleRoleQuickSelect('admin')}
            >
              Admin (Full Access)
            </button>
            <button
              type="button"
              className="btn sm"
              onClick={() => handleRoleQuickSelect('fraud-analyst')}
            >
              Fraud Analyst
            </button>
            <button
              type="button"
              className="btn sm"
              onClick={() => handleRoleQuickSelect('marketing-lead')}
            >
              Marketing Manager
            </button>
            <button
              type="button"
              className="btn sm"
              onClick={() => handleRoleQuickSelect('operator-viewer')}
            >
              Operator Viewer
            </button>
          </div>
        </div>

        <div style={{ position: 'relative', textAlign: 'center', margin: '20px 0 16px' }}>
          <div style={{ position: 'absolute', top: '50%', left: 0, right: 0, height: 1, background: 'var(--line)' }} />
          <span style={{ position: 'relative', background: 'var(--s1)', padding: '0 10px', fontSize: 11, color: 'var(--faint)' }}>
            OR ENTER CREDENTIALS
          </span>
        </div>
        </>)}

        {/* Login Form */}
        <form
          onSubmit={(e) => {
            e.preventDefault();
            handleLogin();
          }}
          style={{ display: 'grid', gap: 14 }}
        >
          <div className="form-group">
            <label>Operator Username / SSO ID</label>
            <input
              type="text"
              className="input-text mono"
              required
              value={username}
              onChange={e => setUsername(e.target.value)}
            />
          </div>

          <div className="form-group">
            <label>Password</label>
            <input
              type="password"
              className="input-text mono"
              required
              value={password}
              onChange={e => setPassword(e.target.value)}
            />
          </div>

          <button
            type="submit"
            className="btn pri"
            disabled={loading}
            style={{ width: '100%', height: 38, marginTop: 8 }}
          >
            {loading ? 'Authenticating...' : 'Sign In to Control Center'}
          </button>
        </form>

        <div style={{ marginTop: 22, paddingTop: 14, borderTop: '1px solid var(--line)', textAlign: 'center', fontSize: 11.5, color: 'var(--faint)' }}>
          DeviceLens · A Roha Labs product · Operator Edition
        </div>
      </div>
    </div>
  );
};
