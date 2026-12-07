import { api } from '../../api/client';
import React, { useState, useEffect } from 'react';
import { NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom';
import { useAuth } from '../../context/AuthContext';
import { useTheme } from '../../context/ThemeContext';
import { CommandPalette } from './CommandPalette';

export const Shell: React.FC = () => {
  const { user, logout, switchRole } = useAuth();
  const { theme, toggleTheme } = useTheme();
  const location = useLocation();
  const navigate = useNavigate();
  const [cmdOpen, setCmdOpen] = useState(false);
  const [userMenuOpen, setUserMenuOpen] = useState(false);
  // network pulse for the top bar and sidebar (the server serves it from a 30 s cache)
  const [pulse, setPulse] = useState<{ ops: number; collectors: number; events: number; cases: number; ok: boolean } | null>(null);
  useEffect(() => {
    let live = true;
    const tick = () => api.getOverview()
      .then(o => live && setPulse({ ops: o.obsPerSec || 0, collectors: o.collectorsReporting || 0, events: o.eventsToday || 0, cases: o.openCases || 0, ok: true }))
      .catch(() => live && setPulse(p => (p ? { ...p, ok: false } : { ops: 0, collectors: 0, events: 0, cases: 0, ok: false })));
    tick();
    const t = window.setInterval(() => { if (!document.hidden) tick(); }, 15_000);
    return () => { live = false; window.clearInterval(t); };
  }, []);

  // Global Cmd+K / Ctrl+K listener
  useEffect(() => {
    const handleKeyDown = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        setCmdOpen(prev => !prev);
      }
    };
    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, []);

  const isSubscriberView = location.pathname.includes('/operate/subscribers');
  const isDeviceView = location.pathname.includes('/operate/devices');

  return (
    <div>
      {/* Sticky top bar */}
      <header className="top">
        {/* Brand */}
        <NavLink to="/operate/overview" className="brand" aria-label="DeviceLens DMC Overview">
          <svg width="28" height="28" viewBox="0 0 40 40" aria-hidden="true">
            <rect x="1" y="1" width="38" height="38" rx="10" fill="var(--acc)" />
            <circle cx="19" cy="19" r="9.5" fill="none" stroke="var(--accink)" strokeWidth="2.6" />
            <circle cx="19" cy="19" r="3.4" fill="var(--accink)" />
            <path d="M26 26l6 6" stroke="var(--accink)" strokeWidth="2.8" strokeLinecap="round" />
          </svg>
          <b>DeviceLens</b>
          {api.isMock && <span className="env mock" title="Running in simulated offline Mock Mode">MOCK</span>}
        </NavLink>

        {/* Command palette search trigger */}
        <div className="cmd-trigger" onClick={() => setCmdOpen(true)} role="search" tabIndex={0}>
          <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
            <circle cx="11" cy="11" r="7" />
            <path d="m20 20-3.5-3.5" />
          </svg>
          <input
            value=""
            placeholder="Search MSISDN, IMSI, IMEI, ICCID..."
            readOnly
            aria-label="Search by MSISDN, IMSI, IMEI or ICCID"
          />
          <span className="kbd">⌘K</span>
        </div>

        {/* View switch */}
        <nav className="switch" aria-label="Primary View Switch">
          <button
            className={isSubscriberView ? 'active' : ''}
            onClick={() => navigate('/operate/subscribers')}
          >
            Subscriber
          </button>
          <button
            className={isDeviceView ? 'active' : ''}
            onClick={() => navigate('/operate/devices/models')}
          >
            Device
          </button>
        </nav>

        {/* live network pulse */}
        {pulse && (
          <button type="button" className={`pulse ${pulse.ok && pulse.collectors > 0 ? '' : 'down'}`} onClick={() => navigate('/operate/live')}
                  title="Collectors reporting in the last 5 minutes and observations per second" style={{ cursor: 'pointer' }}>
            <span className="dot" />
            {pulse.ok && pulse.collectors > 0 ? <>Live <b>{pulse.ops.toLocaleString()}</b> obs/s<span className="wide"> · <b>{pulse.collectors}</b> collectors</span></> : 'No live feed'}
          </button>
        )}

        {/* Right side: tenant + theme + user */}
        <div className="who">
          <button
            onClick={toggleTheme}
            className="btn"
            style={{ width: 32, height: 32, padding: 0 }}
            title={`Switch to ${theme === 'dark' ? 'Light' : 'Dark'} theme`}
            aria-label="Toggle theme"
          >
            {theme === 'dark' ? (
              <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2">
                <circle cx="12" cy="12" r="5" />
                <line x1="12" y1="1" x2="12" y2="3" />
                <line x1="12" y1="21" x2="12" y2="23" />
                <line x1="4.22" y1="4.22" x2="5.64" y2="5.64" />
                <line x1="18.36" y1="18.36" x2="19.78" y2="19.78" />
                <line x1="1" y1="12" x2="3" y2="12" />
                <line x1="21" y1="12" x2="23" y2="12" />
                <line x1="4.22" y1="19.78" x2="5.64" y2="18.36" />
                <line x1="18.36" y1="5.64" x2="19.78" y2="4.22" />
              </svg>
            ) : (
              <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2">
                <path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z" />
              </svg>
            )}
          </button>

          <span className="kbd" style={{ color: 'var(--fg2)' }}>
            {user?.tenant || ''}
          </span>

          <div style={{ position: 'relative' }}>
            <div
              className="av"
              onClick={() => setUserMenuOpen(prev => !prev)}
              title={`${user?.displayName || 'Operator'} (${user?.roles[0] || 'viewer'})`}
            >
              {user?.displayName ? user.displayName.split(' ').map(n => n[0]).join('').slice(0, 2) : 'OP'}
            </div>

            {/* Dropdown Menu */}
            {userMenuOpen && (
              <div
                style={{
                  position: 'absolute',
                  top: 40,
                  right: 0,
                  width: 220,
                  background: 'var(--s1)',
                  border: '1px solid var(--line2)',
                  borderRadius: 9,
                  boxShadow: '0 12px 32px rgba(0,0,0,0.4)',
                  padding: '8px 6px',
                  zIndex: 200,
                  animation: 'rise 0.15s ease-out'
                }}
              >
                <div style={{ padding: '6px 10px 8px', borderBottom: '1px solid var(--line)' }}>
                  <b style={{ display: 'block', fontSize: 13, color: 'var(--fg)' }}>{user?.displayName}</b>
                  <span style={{ fontSize: 11, color: 'var(--mut)', textTransform: 'capitalize' }}>
                    Active role: {user?.roles[0]}
                  </span>
                </div>

                {api.isMock && <div style={{ padding: '6px 0', borderBottom: '1px solid var(--line)' }}>
                  <div className="grp" style={{ padding: '4px 10px', fontSize: 9.5 }}>Demo role switcher</div>
                  {(['admin', 'fraud', 'marketing', 'viewer'] as const).map(role => (
                    <button
                      key={role}
                      onClick={() => {
                        switchRole(role);
                        setUserMenuOpen(false);
                      }}
                      style={{
                        width: '100%',
                        textAlign: 'left',
                        padding: '6px 10px',
                        background: user?.roles[0] === role ? 'var(--accw)' : 'transparent',
                        color: user?.roles[0] === role ? 'var(--acc2)' : 'var(--fg2)',
                        border: 0,
                        borderRadius: 6,
                        cursor: 'pointer',
                        fontSize: 12.5,
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'space-between'
                      }}
                    >
                      <span style={{ textTransform: 'capitalize' }}>{role}</span>
                      {user?.roles[0] === role && <span>✓</span>}
                    </button>
                  ))}
                </div>}

                <div style={{ padding: '4px 0 0' }}>
                  <button
                    onClick={() => {
                      logout();
                      setUserMenuOpen(false);
                      navigate('/login');
                    }}
                    style={{
                      width: '100%',
                      textAlign: 'left',
                      padding: '6px 10px',
                      background: 'transparent',
                      color: 'var(--bad)',
                      border: 0,
                      borderRadius: 6,
                      cursor: 'pointer',
                      fontSize: 12.5
                    }}
                  >
                    Sign out
                  </button>
                </div>
              </div>
            )}
          </div>
        </div>
      </header>

      {/* Main shell layout: sidebar + main view */}
      <div className="layout">
        <aside className="side" aria-label="Operator Sections Navigation">
          {/* Operate */}
          <div className="grp">Operate</div>
          <NavLink to="/operate/overview" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <rect x="3" y="3" width="7" height="7" rx="1.5" />
              <rect x="14" y="3" width="7" height="7" rx="1.5" />
              <rect x="14" y="14" width="7" height="7" rx="1.5" />
              <rect x="3" y="14" width="7" height="7" rx="1.5" />
            </svg>
            Overview
          </NavLink>
          <NavLink to="/operate/live" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M3 12h4l3-8 4 16 3-8h4" />
            </svg>
            Live activity
          </NavLink>
          <NavLink to="/operate/subscribers" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <circle cx="12" cy="8" r="4" />
              <path d="M4 21c1.5-4 4.5-6 8-6s6.5 2 8 6" />
            </svg>
            Subscribers
          </NavLink>
          <NavLink to="/operate/devices/models" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <rect x="7" y="2.5" width="10" height="19" rx="2.5" />
              <path d="M11 18.5h2" />
            </svg>
            Device models
          </NavLink>
          <NavLink to="/operate/catalog" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <rect x="3" y="4" width="18" height="16" rx="2" />
              <path d="M3 9h18" />
            </svg>
            Device catalog
          </NavLink>
          <NavLink to="/operate/fraud" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M12 3l8 4v5c0 4.5-3.4 8.3-8 9-4.6-.7-8-4.5-8-9V7z" />
            </svg>
            Fraud &amp; EIR
            {pulse && pulse.cases > 0 && <span className="badge" title="Open fraud cases">{pulse.cases > 999 ? `${Math.floor(pulse.cases / 1000)}K` : pulse.cases}</span>}
          </NavLink>
          <NavLink to="/operate/alerts" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M6 16V11a6 6 0 0 1 12 0v5l2 2H4z" />
              <path d="M10 20a2 2 0 0 0 4 0" />
            </svg>
            Alerts
          </NavLink>

          {/* Insights */}
          <div className="grp">Insights</div>
          <NavLink to="/insights/landscape" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M4 20V10M10 20V4M16 20v-7M22 20H2" />
            </svg>
            Device analytics
          </NavLink>
          <NavLink to="/insights/readiness" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M5 12a7 7 0 0 1 14 0M8.5 12a3.5 3.5 0 0 1 7 0" />
              <circle cx="12" cy="12" r="1" />
            </svg>
            Network readiness
          </NavLink>
          <NavLink to="/insights/trends" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M3 17l6-6 4 4 8-8" />
              <path d="M17 7h4v4" />
            </svg>
            Trends
          </NavLink>
          <NavLink to="/insights/data-quality" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <circle cx="12" cy="12" r="9" />
              <path d="M12 7v5l3 3" />
            </svg>
            Data quality
          </NavLink>
          <NavLink to="/insights/reports" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M7 3h7l5 5v13H7z" />
              <path d="M14 3v5h5M10 13h6M10 17h6" />
            </svg>
            Reports
          </NavLink>

          {/* Engage */}
          <div className="grp">Engage</div>
          <NavLink to="/engage/segments" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <circle cx="9" cy="9" r="5" />
              <circle cx="15" cy="15" r="5" />
            </svg>
            Segments
          </NavLink>
          <NavLink to="/engage/campaigns" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M3 11l16-7v16L3 13z" />
              <path d="M7 13v5" />
            </svg>
            Campaigns
          </NavLink>
          <NavLink to="/engage/profiles" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <rect x="4" y="4" width="16" height="16" rx="3" />
              <path d="M9 9h6M9 13h6M9 17h4" />
            </svg>
            Device profiles
          </NavLink>

          {/* Configure */}
          <div className="grp">Configure</div>
          <NavLink to="/configure/sources" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M4 6h16M4 12h16M4 18h10" />
            </svg>
            Data sources
          </NavLink>
          <NavLink to="/configure/identity" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <circle cx="12" cy="7" r="4" />
              <path d="M6 21v-2a4 4 0 0 1 4-4h4a4 4 0 0 1 4 4v2" />
            </svg>
            Identity
          </NavLink>
          <NavLink to="/configure/rules" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M12 2v20M17 5H9.5a3.5 3.5 0 0 0 0 7h5a3.5 3.5 0 0 1 0 7H6" />
            </svg>
            Detection rules
          </NavLink>
          <NavLink to="/configure/eir" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z" />
            </svg>
            EIR Gateway
          </NavLink>
          <NavLink to="/configure/connectors" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71" />
              <path d="M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71" />
            </svg>
            Connectors
          </NavLink>
          <NavLink to="/configure/users" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2" />
              <circle cx="9" cy="7" r="4" />
              <path d="M22 21v-2a4 4 0 0 0-3-3.87" />
              <path d="M16 3.13a4 4 0 0 1 0 7.75" />
            </svg>
            Users &amp; roles
          </NavLink>

          {/* System & Help */}
          <div className="grp">System &amp; Help</div>
          <NavLink to="/setup" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <path d="M12 2l3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l6.91-1.01L12 2z" />
            </svg>
            Setup wizard
          </NavLink>
          <NavLink to="/help" className={({ isActive }) => `nv ${isActive ? 'active' : ''}`}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7">
              <circle cx="12" cy="12" r="10" />
              <path d="M9.09 9a3 3 0 0 1 5.83 1c0 2-3 3-3 3" />
              <line x1="12" y1="17" x2="12.01" y2="17" />
            </svg>
            Operator guides
          </NavLink>

          <div className="side-foot">
            {pulse && (
              <div className="status-card">
                <div style={{ display: 'flex', alignItems: 'center', gap: 7, marginBottom: 10, fontSize: 12, color: 'var(--fg2)' }}>
                  <span className="live" />{pulse.ok ? 'All systems reporting' : 'Analytics unreachable'}
                </div>
                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8 }}>
                  <div><div className="k">Events today</div><div className="v">{pulse.events.toLocaleString()}</div></div>
                  <div><div className="k">Open cases</div><div className="v">{pulse.cases.toLocaleString()}</div></div>
                </div>
              </div>
            )}
            <div className="vendor">DeviceLens DMC v1.0 · A Roha Labs product</div>
          </div>
        </aside>

        {/* Page content view */}
        <main>
          <div className="wrap">
            <div key={location.pathname} className="route"><Outlet /></div>
          </div>
        </main>
      </div>

      {/* Global Command palette dialog */}
      <CommandPalette open={cmdOpen} onOpenChange={setCmdOpen} />
    </div>
  );
};
