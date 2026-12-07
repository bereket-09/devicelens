import React, { useState, useEffect } from 'react';
import { useNavigate } from 'react-router-dom';
import * as DialogPrimitive from '@radix-ui/react-dialog';
import { api } from '../../api/client';
import { SearchResult } from '../../types/contracts';

interface CommandPaletteProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
}

export const CommandPalette: React.FC<CommandPaletteProps> = ({ open, onOpenChange }) => {
  const [query, setQuery] = useState('');
  const [results, setResults] = useState<SearchResult | null>(null);
  const [loading, setLoading] = useState(false);
  const navigate = useNavigate();

  useEffect(() => {
    if (!open) {
      setQuery('');
      setResults(null);
      return;
    }
  }, [open]);

  useEffect(() => {
    if (!query.trim()) {
      setResults(null);
      return;
    }
    setLoading(true);
    const timeout = setTimeout(() => {
      api.search(query)
        .then(res => setResults(res))
        .finally(() => setLoading(false));
    }, 100);
    return () => clearTimeout(timeout);
  }, [query]);

  const handleSelect = (url: string) => {
    onOpenChange(false);
    navigate(url);
  };

  const navItems = [
    { label: "Overview Dashboard", url: "/operate/overview", category: "Navigation" },
    { label: "Live Activity Stream", url: "/operate/live", category: "Navigation" },
    { label: "Subscriber Investigation", url: "/operate/subscribers", category: "Navigation" },
    { label: "Device Catalog", url: "/operate/catalog", category: "Navigation" },
    { label: "Fraud & EIR Cases", url: "/operate/fraud", category: "Navigation" },
    { label: "Device Landscape Insights", url: "/insights/landscape", category: "Navigation" },
    { label: "Network Readiness Gaps", url: "/insights/readiness", category: "Navigation" },
    { label: "Audience Segments", url: "/engage/segments", category: "Navigation" },
    { label: "Campaigns Management", url: "/engage/campaigns", category: "Navigation" },
    { label: "Configure Detection Rules", url: "/configure/rules", category: "Configuration" },
    { label: "Configure Identity & Freshness", url: "/configure/identity", category: "Configuration" },
    { label: "Configure Data Sources", url: "/configure/sources", category: "Configuration" },
    { label: "Operator Playbook & Help", url: "/help", category: "Help" }
  ];

  const filteredNav = query.trim()
    ? navItems.filter(item => item.label.toLowerCase().includes(query.toLowerCase()))
    : navItems.slice(0, 6);

  return (
    <DialogPrimitive.Root open={open} onOpenChange={onOpenChange}>
      <DialogPrimitive.Portal>
        <DialogPrimitive.Overlay
          style={{
            position: 'fixed',
            inset: 0,
            backgroundColor: 'rgba(0, 0, 0, 0.72)',
            backdropFilter: 'blur(6px)',
            zIndex: 1000,
            animation: 'rise 0.15s ease-out'
          }}
        />
        <DialogPrimitive.Content
          style={{
            position: 'fixed',
            top: '20%',
            left: '50%',
            transform: 'translateX(-50%)',
            width: '92vw',
            maxWidth: 620,
            maxHeight: '70vh',
            overflow: 'hidden',
            background: 'var(--s1)',
            border: '1px solid var(--line2)',
            borderRadius: 14,
            boxShadow: '0 24px 60px rgba(0, 0, 0, 0.6)',
            zIndex: 1001,
            display: 'flex',
            flexDirection: 'column'
          }}
        >
          {/* Search bar input */}
          <div style={{ display: 'flex', alignItems: 'center', gap: 12, padding: '14px 18px', borderBottom: '1px solid var(--line)' }}>
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="var(--mut)" strokeWidth="2">
              <circle cx="11" cy="11" r="7" />
              <path d="m20 20-3.5-3.5" />
            </svg>
            <input
              autoFocus
              type="text"
              placeholder="Search by MSISDN, IMSI, IMEI, TAC, model, or jump to page..."
              value={query}
              onChange={e => setQuery(e.target.value)}
              style={{
                flex: 1,
                background: 'none',
                border: 0,
                outline: 0,
                font: '500 14px var(--m)',
                color: 'var(--fg)'
              }}
            />
            {query && (
              <button
                onClick={() => setQuery('')}
                style={{ background: 'none', border: 0, color: 'var(--faint)', cursor: 'pointer', fontSize: 13 }}
              >
                Clear
              </button>
            )}
            <span className="kbd">ESC</span>
          </div>

          {/* Results list */}
          <div style={{ flex: 1, overflowY: 'auto', padding: '10px 14px 16px' }}>
            {loading && (
              <div style={{ padding: '14px 8px', color: 'var(--mut)', fontSize: 13, textAlign: 'center' }}>
                Searching operator indices...
              </div>
            )}

            {/* Subscriber matches */}
            {results && results.subscribers.length > 0 && (
              <div style={{ marginBottom: 12 }}>
                <div className="grp">Subscribers</div>
                {results.subscribers.map((s, idx) => (
                  <div
                    key={idx}
                    onClick={() => handleSelect(`/operate/subscribers/${encodeURIComponent(s.msisdn || s.imsi)}`)}
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      padding: '8px 12px',
                      borderRadius: 7,
                      cursor: 'pointer',
                      transition: 'background 0.15s'
                    }}
                    onMouseEnter={e => { (e.currentTarget as HTMLElement).style.background = 'var(--s2)'; }}
                    onMouseLeave={e => { (e.currentTarget as HTMLElement).style.background = 'transparent'; }}
                  >
                    <div>
                      <b className="mono" style={{ fontSize: 14, color: 'var(--fg)' }}>
                        {s.msisdn || s.imsi}
                      </b>
                      <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 2 }}>
                        IMSI: {s.imsi} {s.device ? `· ${s.device}` : ''}
                      </div>
                    </div>
                    <span className="chip sm ok">Confirmed</span>
                  </div>
                ))}
              </div>
            )}

            {/* Device matches */}
            {results && results.devices.length > 0 && (
              <div style={{ marginBottom: 12 }}>
                <div className="grp">Devices (TAC)</div>
                {results.devices.map((d, idx) => (
                  <div
                    key={idx}
                    onClick={() => handleSelect(`/operate/devices/tac/${d.tac}`)}
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      padding: '8px 12px',
                      borderRadius: 7,
                      cursor: 'pointer'
                    }}
                    onMouseEnter={e => { (e.currentTarget as HTMLElement).style.background = 'var(--s2)'; }}
                    onMouseLeave={e => { (e.currentTarget as HTMLElement).style.background = 'transparent'; }}
                  >
                    <div>
                      <b style={{ fontSize: 13.5, color: 'var(--fg)' }}>
                        {d.brand} {d.name}
                      </b>
                      <div className="mono" style={{ fontSize: 12, color: 'var(--mut)', marginTop: 2 }}>
                        TAC {d.tac}
                      </div>
                    </div>
                    <span className="chip sm">Catalog</span>
                  </div>
                ))}
              </div>
            )}

            {/* Model matches */}
            {results && results.models.length > 0 && (
              <div style={{ marginBottom: 12 }}>
                <div className="grp">Device Models</div>
                {results.models.map((m, idx) => (
                  <div
                    key={idx}
                    onClick={() => handleSelect(`/operate/devices/models/${m.modelId}`)}
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      padding: '8px 12px',
                      borderRadius: 7,
                      cursor: 'pointer'
                    }}
                    onMouseEnter={e => { (e.currentTarget as HTMLElement).style.background = 'var(--s2)'; }}
                    onMouseLeave={e => { (e.currentTarget as HTMLElement).style.background = 'transparent'; }}
                  >
                    <div>
                      <b style={{ fontSize: 13.5, color: 'var(--fg)' }}>
                        {m.brand} {m.name}
                      </b>
                      <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 2 }}>
                        Model sheet & NR band chart
                      </div>
                    </div>
                    <span className="chip sm acc">Model View</span>
                  </div>
                ))}
              </div>
            )}

            {/* Navigation matches */}
            <div>
              <div className="grp">Pages & Settings</div>
              {filteredNav.map((item, idx) => (
                <div
                  key={idx}
                  onClick={() => handleSelect(item.url)}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    padding: '8px 12px',
                    borderRadius: 7,
                    cursor: 'pointer'
                  }}
                  onMouseEnter={e => { (e.currentTarget as HTMLElement).style.background = 'var(--s2)'; }}
                  onMouseLeave={e => { (e.currentTarget as HTMLElement).style.background = 'transparent'; }}
                >
                  <span style={{ fontSize: 13.5, color: 'var(--fg)' }}>{item.label}</span>
                  <span style={{ fontSize: 11, color: 'var(--faint)', fontFamily: 'var(--m)' }}>{item.category}</span>
                </div>
              ))}
            </div>

            {results &&
              results.subscribers.length === 0 &&
              results.devices.length === 0 &&
              results.models.length === 0 &&
              filteredNav.length === 0 && (
                <div style={{ padding: '32px 16px', textAlign: 'center', color: 'var(--mut)', fontSize: 13 }}>
                  No identifiers or settings matching "{query}"
                </div>
              )}
          </div>
        </DialogPrimitive.Content>
      </DialogPrimitive.Portal>
    </DialogPrimitive.Root>
  );
};
