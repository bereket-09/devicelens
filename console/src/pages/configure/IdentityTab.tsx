import React, { useState } from 'react';
import { api } from '../../api/client';
import { useToast } from '../../context/ToastContext';

export const IdentityTab: React.FC = () => {
  const { addToast } = useToast();

  const [campaignFreshness, setCampaignFreshness] = useState('30');
  const [fraudFreshness, setFraudFreshness] = useState('14');
  const [shLookupCap, setShLookupCap] = useState('350');
  const [quietHours, setQuietHours] = useState(true);

  const handleSave = () => {
    addToast({
      type: 'success',
      title: 'Identity Settings Saved',
      message: 'Freshness timeouts and lookup throttles updated live.'
    });
  };

  if (!api.isMock) {
    return (
      <div className="panel" style={{ padding: '20px 24px', color: 'var(--mut)', fontSize: 13 }}>
        Not available yet. Identity binding policies are not exposed by the Control Center API.
      </div>
    );
  }

  return (
    <div style={{ display: 'grid', gap: 20 }}>
      {/* Binding sources overview */}
      <div className="panel" style={{ padding: '20px 24px' }}>
        <h3 style={{ margin: '0 0 12px', fontSize: 15, color: 'var(--fg)', textTransform: 'none' }}>
          Authoritative Binding Sources
        </h3>
        <p style={{ margin: '0 0 16px', fontSize: 13, color: 'var(--mut)' }}>
          DeviceLens correlates identity triplets across multiple signaling layers. Highest-confidence sources override weaker inferences.
        </p>

        <div style={{ display: 'grid', gap: 10 }}>
          {[
            { source: 'Provisioning feed (BSS/CRM)', level: 'Authoritative', conf: '100%', enabled: true },
            { source: 'Diameter S6a ULA (UpdateLocationAnswer)', level: 'Signalling Primary', conf: '98%', enabled: true },
            { source: 'Diameter Gy Credit Control Request (CCR)', level: 'Signalling Secondary', conf: '95%', enabled: true },
            { source: 'SS7 MAP InsertSubscriberData (ISD)', level: 'Legacy Mobility', conf: '88%', enabled: true },
            { source: 'Active Diameter Sh / SLh Lookups', level: 'On-Demand Enrichment', conf: '92%', enabled: true }
          ].map((item, idx) => (
            <div
              key={idx}
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                padding: '10px 14px',
                borderRadius: 7,
                background: 'var(--s2)',
                border: '1px solid var(--line)'
              }}
            >
              <div>
                <b style={{ fontSize: 13, color: 'var(--fg)' }}>{item.source}</b>
                <div style={{ fontSize: 11.5, color: 'var(--mut)' }}>{item.level} · Nominal Confidence {item.conf}</div>
              </div>
              <span className="chip sm ok">Active Contributor</span>
            </div>
          ))}
        </div>
      </div>

      {/* Freshness & Lookups Form */}
      <div className="panel" style={{ padding: '20px 24px' }}>
        <h3 style={{ margin: '0 0 14px', fontSize: 15, color: 'var(--fg)', textTransform: 'none' }}>
          Binding Freshness &amp; Rate Throttling
        </h3>

        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 20 }}>
          <div className="form-group">
            <label>Maximum Number Binding Age for Campaigns</label>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <input
                type="number"
                className="input-text mono"
                value={campaignFreshness}
                onChange={e => setCampaignFreshness(e.target.value)}
              />
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>days</span>
            </div>
            <span className="hint">Older bindings are skipped to prevent messaging a recycled number.</span>
          </div>

          <div className="form-group">
            <label>Maximum Binding Age for Fraud Scoring</label>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <input
                type="number"
                className="input-text mono"
                value={fraudFreshness}
                onChange={e => setFraudFreshness(e.target.value)}
              />
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>days</span>
            </div>
            <span className="hint">Baseline learning window for SIM-swapping detection.</span>
          </div>

          <div className="form-group">
            <label>Active Diameter Sh Enrichment Rate Cap</label>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <input
                type="number"
                className="input-text mono"
                value={shLookupCap}
                onChange={e => setShLookupCap(e.target.value)}
              />
              <span style={{ fontSize: 12, color: 'var(--mut)' }}>req/sec</span>
            </div>
            <span className="hint">Protects HSS / UDM from overload during peak migration bursts.</span>
          </div>

          <div className="form-group" style={{ justifyContent: 'center' }}>
            <label style={{ display: 'flex', alignItems: 'center', gap: 8, cursor: 'pointer' }}>
              <input
                type="checkbox"
                checked={quietHours}
                onChange={e => setQuietHours(e.target.checked)}
              />
              <span style={{ fontSize: 13, color: 'var(--fg)' }}>
                Quiet hours: pause active lookups between 01:00 and 05:00
              </span>
            </label>
          </div>
        </div>

        <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 14 }}>
          <button className="btn pri" onClick={handleSave}>
            Apply Identity Policies
          </button>
        </div>
      </div>
    </div>
  );
};
